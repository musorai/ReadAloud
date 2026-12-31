// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.remote.yandex.YandexAuthManager
import org.readaloud.app.data.remote.yandex.YandexGraphQlClient
import org.readaloud.app.data.remote.yandex.YandexHttpClient
import org.readaloud.app.data.remote.yandex.dto.YandexAudiobook
import org.readaloud.app.data.remote.yandex.dto.YandexPlaylistResponse
import org.readaloud.app.data.remote.yandex.dto.YandexSearchItem
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.data.local.BookCache

/**
 * Yandex Books (Яндекс Книги, ex-Bookmate) provider - Yandex provider design
 * 5-6, plan Y1 (anonymous tier).
 *
 * Honesty rules enforced here:
 * - **Search is single-page (plan R8/Y0.5):** every observed response carries
 *   `cursor: ""` and a synthetic cursor is an INTERNAL_ERROR. Page 0 is
 *   truncated to `pageSize-1` so the federation's `fullPage` heuristic
 *   (size >= pageSize) never advertises a second page this source cannot
 *   fill; page > 0 returns empty.
 * - **Card-level availability is Branch B (Y0.10):** search snippets carry no
 *   playability signal, but the 28-book corpus measured ZERO locked-only
 *   books (every book carries at least a track-1 window), so every card
 *   enters ordinary discovery and the detail load computes the exact tier.
 * - **Tier keys on `availability`, never on `duration.preview` (Y0
 *   served-duration verdict):** `available` serves FULL regardless of the
 *   preview field; `partial-available` serves ~preview + one segment and is
 *   STREAM-ONLY (download-eligibility is decided by the worker against
 *   `locked`/`fullDurationMs`, plan R3); `unavailable` or URL-less tracks
 *   become locked rows that render the boundary and are never playable,
 *   enqueueable, or copyable.
 * - Chapter ids are NAMESPACED `"{bookId}-t{trackUuid}"` (the Knigavuhe
 *   finding-16 pattern); track uuids are globally unique.
 * - Audio URLs are session-fresh: details re-fetch the playlist per load and
 *   upsert fresh signed URLs; downloads refresh via the worker's repository
 *   path (Y2).
 * - Failures raise [YandexBooksUnavailableException] (IOException): the
 *   federation reports the source and other sources survive; the detail
 *   screen offers the browser fallback via the cached share link (design 9).
 */
@Singleton
class YandexBookRepository @Inject constructor(
    private val httpClient: YandexHttpClient,
    private val graphQlClient: YandexGraphQlClient,
    private val authManager: YandexAuthManager,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val searchCacheDao: SearchCacheDao,
    private val bookCache: BookCache,
    private val json: Json,
) : BookRepository {

    internal constructor(
        apiBase: String,
        httpClient: YandexHttpClient,
        graphQlClient: YandexGraphQlClient,
        authManager: YandexAuthManager,
        bookDao: BookDao,
        chapterDao: ChapterDao,
        searchCacheDao: SearchCacheDao,
        bookCache: BookCache,
        json: Json,
    ) : this(httpClient, graphQlClient, authManager, bookDao, chapterDao, searchCacheDao, bookCache, json) {
        this.apiBase = apiBase
    }

    private var apiBase: String = API_BASE

    class YandexBooksUnavailableException(message: String) : java.io.IOException(message)

    /**
     * The session exists but the content answered 401: the ladder renders the
     * session-expired row (re-login), never a generic error (design 3).
     */
    class YandexSessionExpiredException(message: String) : java.io.IOException(message)

    /**
     * Re-fetches metadata + playlist and upserts fresh chapter URLs (the
     * signed audio URLs rotate per playlist fetch - Yandex investigation
     * 1.3). Called by the download/copy workers' refresh path (Y2); failures
     * return false and callers keep the existing policy.
     */
    suspend fun refreshChapterUrls(bookId: String): Boolean = runCatching {
        getBookDetails(bookId, BookSource.YANDEX_BOOKS)
        true
    }.getOrDefault(false)

    override suspend fun search(query: SearchQuery): SourcePage {
        require(query.source == BookSource.YANDEX_BOOKS) {
            "YandexBookRepository cannot search ${query.source}"
        }
        // Single-page source (plan R8/Y0.5): every observed response carries
        // `cursor: ""` and a synthetic cursor is an INTERNAL_ERROR. The page
        // reports fullPage = FALSE - the federation never offers a second
        // page, and no result is truncated away to fake that signal.
        if (query.page > 0) return SourcePage(books = emptyList())
        val cacheKey = cacheKey(query)
        (if (query.useQueryCache) searchCacheDao.getAny(cacheKey) else null)?.let { cached ->
            if (cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
                val envelope = org.readaloud.app.data.local.CachedPageEnvelope.decodeOrNull(json, cached.resultsJson)
                if (envelope != null) return SourcePage(books = envelope.books, fromCache = true)
            }
        }
        val result = try {
            graphQlClient.search(query.query)
        } catch (e: YandexHttpClient.YandexException) {
            throw YandexBooksUnavailableException("Yandex Books search failed: ${e.message}")
        }
        val books = result.page
            .filter { it.typeName == "AudioBook" && it.book?.uuid != null }
            .map { it.toBook() }
        if (query.useQueryCache) searchCacheDao.upsert(
            SearchCacheEntity(
                key = cacheKey,
                source = BookSource.YANDEX_BOOKS.name,
                query = query.query,
                resultsJson = org.readaloud.app.data.local.CachedPageEnvelope.encode(
                    json, books, fullPage = false, nextCursor = null,
                ),
                cachedAt = System.currentTimeMillis(),
            ),
        )
        return SourcePage(books = books)
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.YANDEX_BOOKS) { "YandexBookRepository cannot load $source books" }
        val cachedBook = bookDao.getById(bookId, source.name)
        val metadata = fetchMetadata(bookId)
        val playlist = fetchPlaylist(bookId)
        val book = metadata.toBook(cachedBook)
        val chapters = playlist.tracks.mapIndexedNotNull { index, track ->
            track.toChapter(bookId, index + 1)
        }
        // Cache and return the persisted rows (F1.3 semantics): user-owned
        // fields and download state survive the re-cache. The locked boundary
        // rows persist too - the paywall UI renders them offline as well.
        val persisted = bookCache.cache(book, chapters)
        // Social proof is metadata-fresh per load and deliberately not
        // persisted (plan option B): carry the freshly fetched counters over
        // the persisted book so the attribution card is current.
        return persisted.copy(
            book = persisted.book.copy(
                listenersCount = book.listenersCount,
                reviewCount = book.reviewCount,
                rating = book.rating,
                ratingCount = book.ratingCount,
            ),
        )
    }

    private suspend fun fetchMetadata(bookId: String): YandexAudiobook {
        val raw = try {
            httpClient.get("$apiBase/audiobooks/$bookId")
        } catch (e: YandexHttpClient.YandexException) {
            throw YandexBooksUnavailableException("Yandex metadata failed for $bookId: ${e.message}")
        }
        val parsed = runCatching { json.decodeFromString(MetadataResponse.serializer(), raw) }
            .getOrElse { throw YandexBooksUnavailableException("Malformed Yandex metadata for $bookId") }
        return parsed.audiobook ?: throw YandexBooksUnavailableException("Yandex metadata missing audiobook for $bookId")
    }

    private suspend fun fetchPlaylist(bookId: String): YandexPlaylistResponse {
        val credential = runCatching { authManager.credentialHeader() }.getOrNull()
        val raw = try {
            httpClient.get("$apiBase/audiobooks/$bookId/playlists.json", credentialHeader = credential)
        } catch (e: YandexHttpClient.YandexUnauthorizedException) {
            // The session exists but the service rejected it: flip the session
            // state and raise the ladder's session-expired exception (design 3).
            authManager.markExpired()
            throw YandexSessionExpiredException("Yandex session expired for $bookId: ${e.message}")
        } catch (e: YandexHttpClient.YandexException) {
            throw YandexBooksUnavailableException("Yandex playlist failed for $bookId: ${e.message}")
        }
        return runCatching { json.decodeFromString(YandexPlaylistResponse.serializer(), raw) }
            .getOrElse { throw YandexBooksUnavailableException("Malformed Yandex playlist for $bookId") }
    }

    /**
     * The honest empty page (design section 8): the whitelisted showcase
     * queries are unresolved after Y0 (whitelist rejects the SSR-extracted
     * texts; recovery needs a live browser capture), so this source
     * contributes nothing to the new-releases lane rather than a fabricated
     * list. The shelf collapses gracefully (existing empty-page behaviour).
     */
    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage {
        require(source == BookSource.YANDEX_BOOKS) { "YandexBookRepository cannot list $source releases" }
        return SourcePage(books = emptyList())
    }

    override fun getBookmarks(): Flow<List<Book>> =
        bookDao.observeBookmarks().map { entities -> entities.map { it.toDomain() } }

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) {
        bookDao.insertOrIgnore(book.toEntity())
        bookDao.setBookmarked(book.id, book.source.name, bookmarked)
    }

    override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
        bookDao.getById(bookId, source.name)?.toDomain()

    override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? {
        val book = bookDao.getById(bookId, source.name)?.toDomain() ?: return null
        val chapters = chapterDao.getVisibleChapters(bookId, source.name).map { it.toDomain() }
        return BookDetails(book = book, chapters = chapters)
    }

    // --- Mappings ---

    /**
     * Search snippet -> card (Branch B, plan Y1.6): no per-card playability
     * signal exists in the snippet (Y0.10), so every audiobook result enters
     * ordinary discovery; the tier is exact only after the detail load.
     */
    private fun YandexSearchItem.toBook(): Book {
        val b = requireNotNull(book) { "filtered upstream: snippet without book" }
        return Book(
            id = requireNotNull(b.uuid) { "filtered upstream: snippet without uuid" },
            source = BookSource.YANDEX_BOOKS,
            title = b.name.orEmpty().ifBlank { b.uuid },
            author = b.authors.mapNotNull { it.name }.joinToString(", "),
            genre = b.topics.firstOrNull()?.title,
            description = cleanText(b.annotation),
            coverUrl = b.cover?.large,
            durationMs = null, // snippets carry no duration; details fill it (honest)
            url = shareLink(requireNotNull(b.uuid)),
            language = "ru",
            narrator = narrators.mapNotNull { it.name }.joinToString(", ").takeIf { it.isNotBlank() },
            genres = b.topics.mapNotNull { it.title },
            listenersCount = listenersCount,
        )
    }

    private fun YandexAudiobook.toBook(cached: org.readaloud.app.data.local.db.entity.BookEntity?): Book = Book(
        id = uuid,
        source = BookSource.YANDEX_BOOKS,
        title = title ?: cached?.title ?: uuid,
        author = authors.mapNotNull { it.name }.joinToString(", ")
            .ifBlank { cached?.author.orEmpty() },
        genre = topics.firstOrNull()?.title ?: cached?.genre,
        description = cleanText(annotation) ?: cached?.description,
        coverUrl = cover?.large ?: cached?.coverUrl,
        durationMs = duration?.times(1000)?.takeIf { it > 0 } ?: cached?.durationMs,
        url = shareLink ?: cached?.sourceUrl ?: shareLink(uuid),
        language = language ?: "ru",
        languageNative = null,
        narrator = narrators.mapNotNull { it.name }.joinToString(", ").takeIf { it.isNotBlank() }
            ?: cached?.narrator,
        genres = topics.mapNotNull { it.title }.ifEmpty {
            cached?.genres?.let { g -> runCatching { json.decodeFromString<List<String>>(g) }.getOrNull() } ?: emptyList()
        },
        seriesName = seriesList.firstOrNull()?.title ?: cached?.seriesName,
        seriesId = seriesList.firstOrNull()?.uuid ?: cached?.seriesId,
        seriesPosition = seriesList.firstOrNull()?.positionLabel ?: cached?.seriesPosition,
        releaseDate = publicationDate?.times(1000) ?: cached?.releaseDate,
        listenersCount = listenersCount,
        reviewCount = impressionsCount,
    )

    /**
     * Track -> chapter with the entitlement boundary (design 6/7, plan R2):
     * - `available` + URL: fully playable (served FULL regardless of the
     *   preview field - Y0 verdict); `fullDurationMs` stays null.
     * - `partial-available` + URL: playable up to the server-truncated
     *   preview; `durationMs` is the capped length, `fullDurationMs` the
     *   real track length. Stream-only: the download/copy workers treat
     *   `fullDurationMs != null` as not-enqueueable (plan R3).
     * - `unavailable` / missing URL / missing uuid: a locked row that renders
     *   the boundary (paywall UI) and is never playable, enqueueable, or
     *   copyable. `audioUrl` stays empty - there is nothing to fetch, and
     *   probing would violate the no-token-probing rule (design 13).
     */
    private fun org.readaloud.app.data.remote.yandex.dto.YandexTrack.toChapter(
        bookId: String,
        position: Int,
    ): Chapter? {
        val trackUuid = uuid ?: return null
        val seconds = duration?.seconds
        val previewSeconds = duration?.preview
        val audioUrl = progressiveUrl()
        val availability = availability.orEmpty()
        return when {
            availability == "available" && audioUrl != null -> Chapter(
                id = "$bookId-t$trackUuid",
                bookId = bookId,
                bookSource = BookSource.YANDEX_BOOKS,
                position = position,
                title = "Chapter $position",
                audioUrl = audioUrl,
                durationMs = seconds?.times(1000),
                startOffsetMs = 0,
            )
            availability == "partial-available" && audioUrl != null -> {
                val cappedMs = (previewSeconds ?: seconds)?.times(1000)
                val fullMs = seconds?.times(1000)
                Chapter(
                    id = "$bookId-t$trackUuid",
                    bookId = bookId,
                    bookSource = BookSource.YANDEX_BOOKS,
                    position = position,
                    title = "Chapter $position",
                    audioUrl = audioUrl,
                    durationMs = cappedMs,
                    startOffsetMs = 0,
                    locked = false,
                    fullDurationMs = if (fullMs != null && cappedMs != null && fullMs > cappedMs) fullMs else null,
                )
            }
            else -> Chapter(
                id = "$bookId-t$trackUuid",
                bookId = bookId,
                bookSource = BookSource.YANDEX_BOOKS,
                position = position,
                title = "Chapter $position",
                audioUrl = "",
                durationMs = seconds?.times(1000),
                startOffsetMs = 0,
                locked = true,
                fullDurationMs = null,
            )
        }
    }

    /**
     * The chapter audio URL, per the Y0 mixed-shape evidence (2026-12-08):
     * - Some playlists carry the `offline` block with representation-specific
     *   progressive URLs: the `.m3u8`→`.m4a` transform serves the full file
     *   with Range support (verified 206). Used directly.
     * - Others carry ONLY the HLS `url.m3u8` master: the master-level `.m4a`
     *   is 404 (verified) - playback goes through HLS (media3-exoplayer-hls
     *   picked up by DefaultMediaSourceFactory from the URI extension), and
     *   the Y2 download worker resolves the first variant's representation
     *   `.m4a` (verified 206) at download time (one small playlist request
     *   per downloaded chapter).
     */
    private fun org.readaloud.app.data.remote.yandex.dto.YandexTrack.progressiveUrl(): String? {
        val offlineCandidates = listOfNotNull(offline?.maxBitRate?.url, offline?.minBitRate?.url)
            .filter { it.isNotBlank() }
            .map { it.replace(Regex("\\.m3u8(\\?.*)?$"), ".m4a") }
        if (offlineCandidates.isNotEmpty()) return offlineCandidates.first()
        return url?.m3u8?.takeIf { it.isNotBlank() }
    }

    private fun shareLink(uuid: String) = "https://books.yandex.ru/audiobooks/$uuid"

    /** Annotation cleanup (plan Y1.6): normalise `\r\n` runs and trim. */
    private fun cleanText(text: String?): String? =
        text?.replace("\r\n", "\n")?.trim()?.takeIf { it.isNotBlank() }

    private fun cacheKey(query: SearchQuery): String =
        "${query.source.name}:${query.query}:${query.genre ?: "-"}:${query.page}"

    @Serializable
    private data class MetadataResponse(
        val audiobook: YandexAudiobook? = null,
    )

    private companion object {
        const val API_BASE = "https://api.bookmate.yandex.net/api/v5"
        const val CACHE_TTL_MS = 60L * 60L * 1000L // 1 hour (akniga/Knigavuhe parity)
    }
}
