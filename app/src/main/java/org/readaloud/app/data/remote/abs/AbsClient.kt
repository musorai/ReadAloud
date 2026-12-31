// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.readaloud.app.data.local.prefs.SecretBlobRead
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecretRead
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.local.prefs.dataWithIoFallback
import org.readaloud.app.util.catching
import retrofit2.Response
import retrofit2.HttpException

class AbsAuthException : Exception("Audiobookshelf rejected the credentials")
class AbsUnreachableException : Exception("Audiobookshelf server unreachable", )

/**
 * Facade over [AbsApi]: normalizes the user-entered base URL, attaches auth with
 * one single-flighted silent re-login on 401 (the server has no refresh tokens,
 * so the password is kept in [SecureSecretStore]).
 *
 * The JWT lives in the Keystore-backed secret store next to the password
 * (F3.9); [AbsSessionBootstrap] migrates older installs on first use.
 */
@Singleton
class AbsClient @Inject constructor(
    private val api: AbsApi,
    private val json: Json,
    private val dataStore: DataStore<Preferences>,
    private val tokenHolder: AbsTokenHolder,
    private val hostHolder: AbsHostHolder,
    private val secretStore: SecureSecretStore,
) {
    /** Single flight for silent re-logins: one 401 storm logs in once (M27). */
    private val reloginMutex = Mutex()

    /**
     * Session generation (M28): bumped on disconnect, so a re-login that began
     * before the disconnect aborts instead of resurrecting the session.
     */
    private val sessionGeneration = AtomicLong(0L)

    /**
     * Serializes session commits against disconnect clearing (M1): a commit
     * that raced a disconnect is rolled forward or blocked, never interleaved.
     */
    private val sessionMutex = Mutex()

    suspend fun configuredUrl(): String =
        dataStore.dataWithIoFallback().first()[AbsPrefs.URL] ?: ""

    suspend fun baseUrl(): String = normalize(configuredUrl())

    fun normalize(url: String): String = AbsUrls.normalize(url)

    suspend fun coverUrl(itemId: String): String = baseUrl() + "api/items/$itemId/cover"

    /**
     * Performs POST /login against an ALREADY NORMALIZED base and returns the
     * JWT WITHOUT committing anything. The commit happens in [commitSession]
     * (or [login]) only after every validation step succeeded, so a failed
     * attempt never overwrites a working configuration (M26). Taking the base
     * instead of a raw user entry is what keeps the https default and the
     * confirmed http fallback consistent end to end (B1/B2).
     */
    suspend fun authenticate(base: String, username: String, password: String): String {
        val response = api.login(
            base + "login",
            AbsLoginRequest(username = username, password = password),
        )
        if (!response.isSuccessful) {
            response.errorBody()?.close()
            if (response.code() == 401 || response.code() == 403) throw AbsAuthException()
            throw AbsUnreachableException()
        }
        val parsed = json.decodeFromString<AbsLoginResponse>(response.body()?.string().orEmpty())
        return parsed.user?.token ?: throw AbsAuthException()
    }

    /**
     * Current session generation (M28): bumped by every [invalidateSession].
     * The connection manager snapshots it around refresh/connect results and
     * drops the result when it changed (a disconnect raced the request).
     */
    internal fun sessionGenerationValue(): Long = sessionGeneration.get()

    /**
     * Commits the normalized base URL, user, token and password together, and
     * publishes them to the holders (M26). The legacy plain token is removed
     * in the same edit so an older stored value can never be re-migrated over
     * a fresh session (B1, minor 4). Any failing step rolls the stores back;
     * the whole operation is mutually exclusive with [invalidateSession] (M1).
     */
    suspend fun commitSession(base: String, username: String, token: String, password: String) {
        // Review MINOR-1: the generation bump must happen INSIDE the mutex —
        // after its release a waiting silent re-login (an old-server 401 that
        // raced the connect) could acquire the lock first and commit the OLD
        // session over the new one before seeing the bump.
        sessionMutex.withLock {
            commitLocked(base, username, token, password)
            // M1: a committed session is a NEW session — bump the generation so
            // a refreshLibraries that started under the OLD session (e.g. the
            // restore-time fetch of a previous server) drops its result instead
            // of overwriting the new session's library state. (Bumped HERE, not
            // in commitLocked: the silent re-login path commits the SAME
            // session's refreshed token, and its concurrent flights must still
            // skip via the generation/token checks, not abort.)
            sessionGeneration.incrementAndGet()
        }
    }

    private suspend fun commitLocked(base: String, username: String, token: String, password: String) {
        val previous = dataStore.dataWithIoFallback().first()
        val previousUrl = previous[AbsPrefs.URL]
        val previousUser = previous[AbsPrefs.USER]
        val previousLegacy = previous[AbsPrefs.LEGACY_TOKEN]
        // Re-check MINOR-4: snapshot the previous SECRET BLOBS before
        // overwriting them, THROUGH the secret store (its own
        // @SecretsDataStore). The first version of this snapshot read/wrote the
        // SETTINGS DataStore — a failed PASSWORD save left the new token in
        // place under the rolled-back URL, so one server's token could be sent
        // to another server on the next cold start.
        val previousTokenBlob = secretStore.rawBlob(SecretKey.TOKEN)
        val previousPasswordBlob = secretStore.rawBlob(SecretKey.PASSWORD)
        dataStore.edit { prefs ->
            prefs[AbsPrefs.URL] = base
            prefs[AbsPrefs.USER] = username
            prefs.remove(AbsPrefs.LEGACY_TOKEN)
        }
        // MINOR-2: whether the NEW token reached the store decides how far
        // the rollback may go — a saved token whose previous value is unknown
        // must never end up paired with the old server's URL.
        var tokenSaved = false
        try {
            secretStore.save(SecretKey.TOKEN, token)
            tokenSaved = true
            secretStore.save(SecretKey.PASSWORD, password)
        } catch (e: Throwable) {
            // Roll the stores back so no half session stays behind (minor 4):
            // the previous blobs are RESTORED, not deleted.
            //
            // M2: distinguish absent/unreadable. A restore of the TOKEN that
            // itself FAILS must not leave the NEW token under the rolled-back
            // URL — delete the token (forces re-auth) instead. A token snapshot
            // that could not be READ is skipped entirely: the previous value is
            // unknown, and treating it as absent would delete a working token.
            var tokenHandled = false // restore or delete CONFIRMED
            when (val previousToken = previousTokenBlob) {
                is SecretBlobRead.Blob -> {
                    val restored = catching {
                        secretStore.putRawBlob(SecretKey.TOKEN, previousToken.value)
                    }.isSuccess
                    if (restored) {
                        tokenHandled = true
                    } else {
                        tokenHandled = catching { secretStore.delete(SecretKey.TOKEN) }.isSuccess
                    }
                }
                SecretBlobRead.Absent -> tokenHandled =
                    catching { secretStore.putRawBlob(SecretKey.TOKEN, null) }.isSuccess
                SecretBlobRead.Unreadable -> Unit // skipped: previous value unknown
            }
            when (val previousPassword = previousPasswordBlob) {
                is SecretBlobRead.Blob ->
                    catching { secretStore.putRawBlob(SecretKey.PASSWORD, previousPassword.value) }
                SecretBlobRead.Absent -> catching { secretStore.putRawBlob(SecretKey.PASSWORD, null) }
                SecretBlobRead.Unreadable -> Unit
            }
            dataStore.edit { prefs ->
                if (tokenSaved && !tokenHandled) {
                    // MINOR-2: the NEW token is still in the store (its save
                    // succeeded) but neither the restore nor the delete is
                    // confirmed. Rolling the URL back would pair the old host
                    // with the new server's token on the next cold start —
                    // CLEAR the URL instead, forcing a fresh sign-in.
                    prefs.remove(AbsPrefs.URL)
                } else {
                    if (previousUrl != null) prefs[AbsPrefs.URL] = previousUrl else prefs.remove(AbsPrefs.URL)
                }
                if (previousUser != null) prefs[AbsPrefs.USER] = previousUser else prefs.remove(AbsPrefs.USER)
                if (previousLegacy != null) prefs[AbsPrefs.LEGACY_TOKEN] = previousLegacy
            }
            throw e
        }
        tokenHolder.set(token)
        hostHolder.set(base)
    }

    /**
     * Bumps the session generation and drops the in-memory token. Called on
     * disconnect: a concurrent re-login that began before this call aborts
     * (M28), and because it shares [sessionMutex] with [commitSession], an
     * in-flight login can never commit behind the clearing (M1).
     */
    suspend fun invalidateSession() {
        sessionMutex.withLock {
            sessionGeneration.incrementAndGet()
            tokenHolder.set(null)
        }
    }

    suspend fun storedPassword(): String? = secretStore.readSecret()

    suspend fun libraries(): AbsLibrariesResponse = withAuthRetry { base ->
        api.libraries(base + "api/libraries")
    }

    /**
     * Single-attempt library fetch against an EXPLICIT (normalized) base with
     * the given credentials published in the holders. Used by the connect flow
     * to validate NEW credentials before anything is committed (M26); the
     * interceptor supplies the Authorization header from the holders. 401/403
     * surface as [AbsAuthException], everything else as unreachable (minor 3).
     */
    internal suspend fun fetchLibraries(base: String): AbsLibrariesResponse = try {
        api.libraries(AbsUrls.normalize(base) + "api/libraries")
    } catch (e: HttpException) {
        if (e.code() == 401 || e.code() == 403) throw AbsAuthException()
        throw AbsUnreachableException()
    } catch (e: IOException) {
        // Keep the cause: connect()'s TLS classifier walks it, so a TLS
        // failure during the library fetch still reaches the D6 fallback.
        throw (AbsUnreachableException().initCause(e))
    }

    suspend fun items(
        libraryId: String,
        page: Int,
        limit: Int,
        sort: String,
        sortDesc: Boolean,
        filter: String? = null,
    ): AbsItemsResponse = withAuthRetry { base ->
        // The server reads `desc` ('1'/'0'), NOT `sortDesc`; sending sortDesc is
        // silently ignored and the sort direction stays ascending (v0.0.13 fix).
        val filterPart = if (filter != null) "&filter=${filter.encodedFilterValue()}" else ""
        api.items(
            base + "api/libraries/$libraryId/items?limit=$limit&page=$page&sort=$sort&desc=${if (sortDesc) 1 else 0}$filterPart",
        )
    }

    suspend fun search(libraryId: String, query: String, limit: Int? = null): AbsSearchResponse =
        withAuthRetry { base ->
            // A1: ABS 2.38 reads `limit = req.query.limit || 12` with NO
            // pagination — without an explicit limit a lookup can miss the
            // match past the 12th hit.
            api.search(
                base + "api/libraries/$libraryId/search?q=${query.encodeUrlComponent()}" +
                    (limit?.let { "&limit=$it" } ?: ""),
            )
        }

    /**
     * C6: `?expanded=1` is REQUIRED. Without it ABS 2.38 omits `media.tracks`
     * entirely (only `media.audioFiles` stays), and a tracks-only reader saw
     * every book as one chapter at file/0, so playback failed. The expanded
     * response carries tracks with `startOffset`/`duration`/`ino` (recorded in
     * `app/src/test/fixtures/abs/live/item_*_expanded.json`); `media.chapters`
     * is present in both shapes for later use (F3.7).
     */
    suspend fun item(itemId: String): AbsItem = withAuthRetry { base ->
        api.item(base + "api/items/$itemId?expanded=1")
    }

    /**
     * Phase 12/13 reuse surface (plan Task 10.7): the server computes these;
     * the client never reimplements shelf logic, series ordering, or filter
     * vocabularies. All verified against ABS v2.38.0 on 2026-12-06.
     */
    suspend fun personalizedShelves(libraryId: String): List<AbsShelf> = withAuthRetry { base ->
        api.personalized(base + "api/libraries/$libraryId/personalized")
    }

    suspend fun series(libraryId: String, page: Int = 0, limit: Int = 20): AbsSeriesListResponse =
        withAuthRetry { base ->
            api.series(base + "api/libraries/$libraryId/series?limit=$limit&page=$page")
        }

    suspend fun filterData(libraryId: String): AbsFilterData = withAuthRetry { base ->
        api.filterData(base + "api/libraries/$libraryId/filterdata")
    }

    suspend fun itemsInProgress(): AbsItemsInProgress = withAuthRetry { base ->
        api.itemsInProgress(base + "api/me/items-in-progress")
    }

    suspend fun progressAll(): List<AbsProgress> = withAuthRetry { base ->
        api.progressAll(base + "api/me/progress")
    }

    /**
     * F3.7: ONE item's progress record (GET /api/me/progress/{itemId}; the
     * recorded `progress_get.json` shape). A missing record (404) surfaces as
     * HttpException — the caller's `catching` turns it into "no server
     * progress", which keeps the local position.
     */
    suspend fun progress(itemId: String): AbsProgress = withAuthRetry { base ->
        api.progress(base + "api/me/progress/$itemId")
    }

    /**
     * currentTimeMs/durationMs are milliseconds; the API stores seconds.
     *
     * PR-0A: ABS's batch endpoint (`POST/PATCH api/me/progress/batch/update`,
     * `batchUpdateMediaProgress`) expects a RAW JSON ARRAY and checks
     * `req.body.length`, so the old `{"mediaProgress":[...]}` wrapper got
     * `400 'Missing request payload'` on every push. Send instead
     * `PATCH api/me/progress/<itemId>` (`MeController` single-item update,
     * answers `200` plain `"OK"`) with a FLAT object:
     * - `currentTime` = seconds double (always present);
     * - `duration` = seconds double ONLY when known and > 0 (MINOR-4: an
     *   unknown duration is OMITTED, never sent as 0, which would overwrite
     *   the server's stored duration);
     * - NEVER `isFinished` (on ABS `isFinished: false` resets `currentTime`
     *   to 0; omitting it avoids both that reset and auto-finishing), never
     *   `libraryItemId`, `mediaProgress` or `ebookLocation: null` (the URL
     *   path already identifies the item).
     * [withAuthRetry] closes the 401 `errorBody` before its single silent
     * re-login and re-sends this reusable [RequestBody] on the retry.
     */
    suspend fun reportProgress(itemId: String, currentTimeMs: Long, durationMs: Long?) {
        val payloadJson = Json(json) { explicitNulls = false }
        val payload = buildJsonObject {
            put("currentTime", currentTimeMs / 1000.0)
            if (durationMs != null && durationMs > 0) {
                put("duration", durationMs / 1000.0)
            }
        }
        val body = payloadJson.encodeToString(payload)
            .toRequestBody("application/json".toMediaType())
        val response = withAuthRetry { base ->
            api.updateMediaProgress(
                base + "api/me/progress/$itemId",
                body,
            )
        }
        // A failed progress write is a real failure, not silence (M27/M28).
        // Close BOTH body and errorBody so no socket/response leaks.
        try {
            if (!response.isSuccessful) throw AbsUnreachableException()
        } finally {
            response.body()?.close()
            response.errorBody()?.close()
        }
    }

    /**
     * Phase 0 audio-bookmark transport. ABS identifies a bookmark by its
     * numeric [time] in seconds; renaming keeps that identity, while moving is
     * DELETE old followed by POST new. There is deliberately no Phase 0 local
     * bookmark table or text-edition/CFI mapping here. Later reconciliation
     * must treat times within ±1 second as one logical bookmark.
     */
    suspend fun bookmarks(itemId: String): List<AbsBookmark> = withAuthRetry { base ->
        api.bookmarks(base + "api/me/bookmarks/$itemId")
    }

    suspend fun createBookmark(itemId: String, time: Double?, title: String): AbsBookmark {
        val body = bookmarkBody(time, title)
        return decodeBookmark(withAuthRetry { base ->
            api.createBookmark(base + "api/me/item/$itemId/bookmark", body)
        })
    }

    suspend fun updateBookmark(itemId: String, time: Double?, title: String): AbsBookmark {
        val body = bookmarkBody(time, title)
        return decodeBookmark(withAuthRetry { base ->
            api.updateBookmark(base + "api/me/item/$itemId/bookmark", body)
        })
    }

    suspend fun deleteBookmark(itemId: String, time: Double) {
        val response = withAuthRetry { base ->
            api.deleteBookmark(base + "api/me/item/$itemId/bookmark/${bookmarkPathTime(time)}")
        }
        try {
            if (!response.isSuccessful) throw AbsUnreachableException()
        } finally {
            response.body()?.close()
            response.errorBody()?.close()
        }
    }

    suspend fun moveBookmark(itemId: String, oldTime: Double, newTime: Double?, title: String): AbsBookmark {
        deleteBookmark(itemId, oldTime)
        return createBookmark(itemId, newTime, title)
    }

    private fun bookmarkBody(time: Double?, title: String) = buildJsonObject {
        put("time", time)
        put("title", title)
    }.toString().toRequestBody("application/json".toMediaType())

    private fun decodeBookmark(response: Response<ResponseBody>): AbsBookmark = try {
        if (!response.isSuccessful) throw AbsUnreachableException()
        json.decodeFromString(response.body()?.string().orEmpty())
    } finally {
        response.body()?.close()
        response.errorBody()?.close()
    }

    private fun bookmarkPathTime(time: Double): String =
        BigDecimal.valueOf(time).stripTrailingZeros().toPlainString()

    suspend fun downloadItem(itemId: String): Response<ResponseBody> = withAuthRetry { base ->
        api.downloadItem(base + "api/items/$itemId/download")
    }

    /**
     * D3 (F4.8 prerequisite, no worker changes here): writes the item's
     * chapter list. The body MUST be `{"chapters":[{index,start,end,title}]}`
     * (start/end in seconds) — a raw array answers `400 Bad Request`.
     * A2: the server REJECTS THE WHOLE BATCH (400) when any title is
     * null/empty/non-string, so a blank title is replaced with a
     * "Chapter <index+1>" fallback here; the server IGNORES `index` (the
     * array POSITION is the stored chapter id), so the list must arrive in
     * final order. NOTE for the worker: the endpoint answers `500` while the
     * item's media has no audio tracks (right after an upload, until the scan
     * finishes) — wait/retry there. A success answers
     * `200 {"success":true,"updated":true}`. Returns the raw [Response] so
     * the copy worker can map status codes (F4.8).
     */
    suspend fun postChapters(itemId: String, chapters: List<AbsChapterUpload>): Response<ResponseBody> =
        withAuthRetry { base ->
            val body = AbsChaptersBody(
                chapters.map { chapter ->
                    chapter.copy(title = chapter.title.ifBlank { "Chapter ${chapter.index + 1}" })
                },
            )
            api.postChapters(base + "api/items/$itemId/chapters", body)
        }

    /**
     * F4.8 prerequisite: the pre-upload "already on your server" lookup.
     * MANDATORY before an upload, because ABS 2.38 answers a duplicate upload
     * with `200 "OK"` and APPENDS the files to the existing item on the next
     * scan (fixtures `upload_duplicate_title_author.json`); there is no 409 to
     * react to.
     *
     * A1: the server search caps at `limit = req.query.limit || 12` with no
     * pagination, so an explicit `&limit=100` rides along; when the window
     * comes back FULL (hits == limit) the exact match could still be outside
     * it, so the lookup retries ONCE wider and, if still full, returns
     * [AbsTitleAuthorLookup.Inconclusive] — a distinct result the copy worker
     * maps to "refuse to upload" instead of risking a duplicate.
     *
     * A3: the author matches against `authors[].name` (per-author, the
     * reliable form for multi-author books) OR the comma-joined display
     * `authorName`, all NFC-normalized with whitespace collapsed,
     * case-insensitively; title likewise. `null`/blank author matches any
     * author.
     */
    suspend fun findItemByTitleAuthor(
        libraryId: String,
        title: String,
        author: String,
    ): AbsTitleAuthorLookup {
        val wantedTitle = normalizeForLookup(title)
        if (wantedTitle.isEmpty()) return AbsTitleAuthorLookup.NotFound
        val wantedAuthor = normalizeForLookup(author)

        suspend fun decide(hits: List<AbsItem>): AbsTitleAuthorLookup =
            hits.firstOrNull { item ->
                val meta = item.media?.metadata ?: item.mediaMetadata
                val titleMatches = normalizeForLookup(meta?.title) == wantedTitle
                val authorMatches = wantedAuthor.isEmpty() || run {
                    val authorNames = buildList {
                        add(meta?.authorName)
                        meta?.authors?.forEach { add(it.name) }
                    }
                    authorNames.any { normalizeForLookup(it) == wantedAuthor }
                }
                titleMatches && authorMatches
            }?.let { AbsTitleAuthorLookup.Found(it) } ?: AbsTitleAuthorLookup.NotFound

        // First window: explicit limit (A1).
        val first = search(libraryId, title, limit = LOOKUP_LIMIT).book.map { it.libraryItem }
        if (first.size < LOOKUP_LIMIT) return decide(first)
        // Full window: the match could be past it — one wider retry.
        val wider = search(libraryId, title, limit = LOOKUP_LIMIT_WIDE).book.map { it.libraryItem }
        if (wider.size < LOOKUP_LIMIT_WIDE) return decide(wider)
        return AbsTitleAuthorLookup.Inconclusive
    }

    /** NFC-normalize, collapse whitespace runs, trim, lower-case (A3). */
    private fun normalizeForLookup(value: String?): String =
        java.text.Normalizer.normalize(value.orEmpty(), java.text.Normalizer.Form.NFC)
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase()

    suspend fun upload(
        title: String,
        author: String,
        libraryId: String,
        folderId: String,
        files: List<Pair<String, java.io.File>>,
        cover: java.io.File? = null,
    ): Response<ResponseBody> = withAuthRetry { base ->
        val parts = mutableListOf<MultipartBody.Part>()
        val text = { value: String -> value.toRequestBody("text/plain".toMediaType()) }
        parts.add(MultipartBody.Part.createFormData("title", null, text(title)))
        parts.add(MultipartBody.Part.createFormData("author", null, text(author)))
        parts.add(MultipartBody.Part.createFormData("library", null, text(libraryId)))
        parts.add(MultipartBody.Part.createFormData("folder", null, text(folderId)))
        files.forEach { (name, file) ->
            parts.add(
                MultipartBody.Part.createFormData(
                    "files",
                    name,
                    file.asRequestBody("application/octet-stream".toMediaType()),
                ),
            )
        }
        cover?.let {
            parts.add(
                MultipartBody.Part.createFormData("cover", it.name, it.asRequestBody("image/jpeg".toMediaType())),
            )
        }
        api.upload(base + "api/upload", parts)
    }

    private suspend fun <T> withAuthRetry(block: suspend (base: String) -> T): T {
        val tokenAtStart = tokenHolder.token.value
        val generation = sessionGeneration.get()
        val direct = try {
            block(baseUrl())
        } catch (e: HttpException) {
            if (e.code() != 401) throw e
            null
        } catch (e: IOException) {
            throw AbsUnreachableException()
        }
        // H11: a 401 can arrive as an HttpException (parsed endpoints) OR as a
        // Response<T> with code 401 (upload/download/progress). Both re-login.
        if (direct != null) {
            val unauthorized = direct is Response<*> && direct.code() == 401
            if (!unauthorized) return direct
            (direct as? Response<*>)?.errorBody()?.close()
        }
        reloginOnce(tokenAtStart, generation)
        // A retry that STILL fails with 401/403 is a broken session, not a
        // network problem (minor 3).
        return try {
            block(baseUrl())
        } catch (e: HttpException) {
            if (e.code() == 401 || e.code() == 403) throw AbsAuthException()
            throw e
        }
    }

    /**
     * One silent re-login, shared by every concurrent 401 (M27): the first
     * flight logs in, the others skip when the token already changed while
     * they waited on the mutex. A disconnect since the failed request began
     * aborts (M28) — checked BOTH before the login and again inside the
     * commit, which shares [sessionMutex] with the disconnect clearing, so an
     * in-flight /login can never resurrect a disconnected session (M1).
     */
    private suspend fun reloginOnce(tokenAtStart: String?, generation: Long) {
        reloginMutex.withLock {
            if (sessionGeneration.get() != generation) throw AbsAuthException()
            if (tokenHolder.token.value != tokenAtStart) return
            val base = baseUrl()
            if (base.isBlank()) throw AbsAuthException()
            val password = (secretStore.read(SecretKey.PASSWORD) as? SecretRead.Value)?.text
                ?: throw AbsAuthException()
            val username = dataStore.dataWithIoFallback().first()[AbsPrefs.USER]
                ?: throw AbsAuthException()
            // Network login OUTSIDE the session mutex; commit inside it.
            val token = authenticate(base, username, password)
            sessionMutex.withLock {
                if (sessionGeneration.get() != generation) throw AbsAuthException()
                // MINOR-2: a just-finished sign-in-again may have committed NEW
                // credentials while this re-login waited on the mutex. Its
                // token differs from the one this re-login started with, so
                // the stale re-login aborts instead of overwriting it.
                if (tokenHolder.token.value != tokenAtStart) return
                commitLocked(base, username, token, password)
            }
        }
    }

    private companion object {
        /** A1: the first lookup window; ABS's search default is only 12. */
        private const val LOOKUP_LIMIT = 100

        /** A1: the single wider retry before declaring the lookup inconclusive. */
        private const val LOOKUP_LIMIT_WIDE = 1000

        fun String.encodeUrlComponent(): String = java.net.URLEncoder.encode(this, "UTF-8")

        /**
         * H7 (F3.5): the items filter value must be BASE64-encoded, then
         * URL-encoded. Recorded live against ABS 2.38.0 (fixtures in
         * `app/src/test/fixtures/abs/live/`, README section a): a RAW value in
         * `filter=<group>.<value>` matches nothing in every group (authors,
         * series, narrators, genres), and a raw Cyrillic value CRASHES the
         * server process (SQLite "unrecognized token"). The base64 value with
         * its `=` padding must also be URL-encoded. The `group` prefix before
         * the first dot stays verbatim; only the value is encoded:
         * `authors.<id>` -> `authors.MThhNWEy...`, `narrators.<name>` ->
         * `narrators.TWFyY3VzIFJlZWQ%3D`.
         */
        fun String.encodedFilterValue(): String {
            val dot = indexOf('.')
            if (dot < 0) return encodeUrlComponent()
            val group = substring(0, dot)
            val value = substring(dot + 1)
            val base64 = java.util.Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
            return "$group.${base64.encodeUrlComponent()}"
        }
    }
}
