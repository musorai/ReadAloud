package org.readaloud.app.data.remote.abs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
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

    suspend fun configuredUrl(): String =
        dataStore.dataWithIoFallback().first()[AbsPrefs.URL] ?: ""

    suspend fun baseUrl(): String = normalize(configuredUrl())

    fun normalize(url: String): String = AbsUrls.normalize(url)

    suspend fun fileUrl(itemId: String, ino: Long): String =
        baseUrl() + "api/items/$itemId/file/$ino"

    suspend fun coverUrl(itemId: String): String = baseUrl() + "api/items/$itemId/cover"

    /**
     * Performs POST /login and returns the JWT WITHOUT committing anything.
     * The commit happens in [commitSession] (or [login]) only after every
     * validation step succeeded, so a failed attempt never overwrites a
     * working configuration (M26).
     */
    suspend fun authenticate(url: String, username: String, password: String): String {
        val base = normalize(url)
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
     * [authenticate] plus the session commit. This is the SILENT re-login path
     * (called from [withAuthRetry]) for an already-configured server.
     */
    suspend fun login(url: String, username: String, password: String): String {
        val token = authenticate(url, username, password)
        commitSession(url, username, token, password)
        return token
    }

    /**
     * Commits URL, user, token and password together, and publishes them to the
     * holders. Called only after login (and, for [AbsConnectionManager.connect],
     * the library fetch) succeeded (M26).
     */
    suspend fun commitSession(url: String, username: String, token: String, password: String) {
        dataStore.edit { prefs ->
            prefs[AbsPrefs.URL] = url.trim()
            prefs[AbsPrefs.USER] = username
        }
        secretStore.save(SecretKey.TOKEN, token)
        secretStore.save(SecretKey.PASSWORD, password)
        tokenHolder.set(token)
        hostHolder.set(url)
    }

    /**
     * Bumps the session generation and drops the in-memory token. Called on
     * disconnect: a concurrent re-login that began before this call aborts
     * (M28) instead of re-signing the user in behind their back.
     */
    fun invalidateSession() {
        sessionGeneration.incrementAndGet()
        tokenHolder.set(null)
    }

    suspend fun storedPassword(): String? = secretStore.readSecret()

    suspend fun libraries(): AbsLibrariesResponse = withAuthRetry { base ->
        api.libraries(base + "api/libraries")
    }

    /**
     * Single-attempt library fetch against an EXPLICIT base with the given
     * credentials published in the holders. Used by the connect flow to
     * validate NEW credentials before anything is committed (M26); the
     * interceptor supplies the Authorization header from the holders.
     */
    internal suspend fun fetchLibraries(base: String): AbsLibrariesResponse = try {
        api.libraries(AbsUrls.normalize(base) + "api/libraries")
    } catch (e: IOException) {
        throw AbsUnreachableException()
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
        // `filter` uses the server's dot syntax (verified 2026-12-06):
        // filter=authors.<id>, series.<id>, narrators.<name>, genres.<genre>.
        val filterPart = if (filter != null) "&filter=${filter.encodeUrlComponent()}" else ""
        api.items(
            base + "api/libraries/$libraryId/items?limit=$limit&page=$page&sort=$sort&desc=${if (sortDesc) 1 else 0}$filterPart",
        )
    }

    suspend fun search(libraryId: String, query: String): AbsSearchResponse = withAuthRetry { base ->
        api.search(base + "api/libraries/$libraryId/search?q=${query.encodeUrlComponent()}")
    }

    suspend fun item(itemId: String): AbsItem = withAuthRetry { base ->
        api.item(base + "api/items/$itemId")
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

    /** currentTimeMs/durationMs are milliseconds; the API stores seconds. */
    suspend fun reportProgress(itemId: String, currentTimeMs: Long, durationMs: Long) {
        val response = withAuthRetry { base ->
            api.progressUpdate(
                base + "api/me/progress/batch/update",
                AbsProgressBatch(
                    mediaProgress = listOf(
                        AbsProgressUpdate(
                            libraryItemId = itemId,
                            currentTime = currentTimeMs / 1000.0,
                            duration = durationMs / 1000.0,
                        ),
                    ),
                ),
            )
        }
        // A failed progress write is a real failure, not silence (M27/M28).
        if (!response.isSuccessful) {
            response.errorBody()?.close()
            throw AbsUnreachableException()
        }
        response.body()?.close()
    }

    suspend fun downloadItem(itemId: String): Response<ResponseBody> = withAuthRetry { base ->
        api.downloadItem(base + "api/items/$itemId/download")
    }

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
        return block(baseUrl())
    }

    /**
     * One silent re-login, shared by every concurrent 401 (M27): the first
     * flight logs in, the others skip when the token already changed while
     * they waited on the mutex. A disconnect since the failed request began
     * aborts the re-login (M28).
     */
    private suspend fun reloginOnce(tokenAtStart: String?, generation: Long) {
        reloginMutex.withLock {
            if (sessionGeneration.get() != generation) throw AbsAuthException()
            if (tokenHolder.token.value != tokenAtStart) return
            val url = configuredUrl()
            if (url.isBlank()) throw AbsAuthException()
            val password = (secretStore.read(SecretKey.PASSWORD) as? SecretRead.Value)?.text
                ?: throw AbsAuthException()
            val username = dataStore.dataWithIoFallback().first()[AbsPrefs.USER]
                ?: throw AbsAuthException()
            login(url, username, password)
        }
    }

    private companion object {
        fun String.encodeUrlComponent(): String = java.net.URLEncoder.encode(this, "UTF-8")
    }
}
