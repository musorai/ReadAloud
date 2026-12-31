// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.BookCache
import org.readaloud.app.data.local.CachedPageEnvelope
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.remote.RateLimitException
import org.readaloud.app.data.remote.youtube.YouTubeExtractorGateway
import org.readaloud.app.data.remote.youtube.YouTubeHttpClient
import org.readaloud.app.data.remote.youtube.YouTubeLinks
import org.readaloud.app.data.remote.youtube.YouTubeListItem
import org.readaloud.app.data.remote.youtube.YouTubeListKind
import org.readaloud.app.data.remote.youtube.YouTubePlaylistPage
import org.readaloud.app.data.remote.youtube.YouTubeStreamResolver
import org.readaloud.app.data.remote.youtube.YouTubeStreamUnavailableException
import org.readaloud.app.data.remote.youtube.YouTubeVideoInfo
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository

/**
 * YouTube audiobook source (anonymous, via NewPipeExtractor).
 *
 * Model rules (YOUTUBE_PROVIDER_DESIGN):
 * - Single video -> one `Book` (`id = "ytv_<videoId>"`). YouTube chapter markers
 *   become `Chapter`s sharing ONE stable link `audioUrl` with `startOffsetMs`
 *   offsets (the Akniga/ABS shared-file pattern); no markers -> one full-length chapter.
 * - A playlist -> one `Book` (`id = "ytp_<playlistId>"`) whose chapters are the
 *   playlist's videos in order (each with its own per-video link URL so downloads
 *   group one unit per video). Playlist items never resolve `StreamInfo` up front —
 *   links resolve lazily on play/download.
 * - `Chapter.audioUrl` is ALWAYS a stable `/readaloud-link/` URL resolved to fresh
 *   progressive M4A (itag 140 -> 139) by `YouTubeHttpClient.mediaClient` — never a
 *   6-hour-expiring `googlevideo.com` URL. Only progressive M4A is offered.
 * - `narrationType` is UNKNOWN (never guess human vs AI), `author` is the uploader
 *   channel (never invented as author/narrator), `rating` is null (0–5 star field),
 *   and `supportsLanguageFilter` is false in capabilities.
 */
@Singleton
class YouTubeBookRepository @Inject constructor(
    private val httpClient: YouTubeHttpClient,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val searchCacheDao: SearchCacheDao,
    private val bookCache: BookCache,
    private val json: Json,
) : BookRepository {

    private val gateway: YouTubeExtractorGateway get() = httpClient.gateway

    private val continuationLock = Any()
    private val searchPageTokens = LinkedHashMap<String, Any>()

    override suspend fun search(query: SearchQuery): SourcePage {
        require(query.source == BookSource.YOUTUBE) { "YouTube repository cannot search ${query.source}" }
        val raw = query.query.trim()
        if (raw.isEmpty()) return getNewReleases(BookSource.YOUTUBE, query.page, null)

        // Pasted YouTube URLs resolve directly (no text-search round trip, no manual steps).
        if (isUrlInput(raw)) {
            return searchByUrl(raw)
        }

        val normalized = raw.replace(Regex("\\s+"), " ")
        val cacheKey = "YOUTUBE:$normalized:${query.page}"
        val now = System.currentTimeMillis()
        if (query.useQueryCache) {
            val cached = runCatching { searchCacheDao.getAny(cacheKey) }.getOrNull()
            if (cached != null && now - cached.cachedAt <= SEARCH_CACHE_TTL_MS) {
                val env = runCatching { CachedPageEnvelope.decode(json, cached.resultsJson) }.getOrNull()
                if (env != null) {
                    return SourcePage(
                        books = env.books,
                        fullPage = env.fullPage,
                        nextCursor = env.nextCursor,
                        fromCache = true,
                    )
                }
            }
        }

        val page = try {
            withContext(Dispatchers.IO) { fetchSearchPage(normalized, query.page.coerceAtLeast(0)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Failure contract: never return an empty page for a failed fetch; serve local cache
            // flagged fromCache=true when present, otherwise throw typed unavailability.
            val stale = if (query.useQueryCache) runCatching { searchCacheDao.getAny(cacheKey) }.getOrNull() else null
            val env = stale?.let { runCatching { CachedPageEnvelope.decode(json, it.resultsJson) }.getOrNull() }
            if (env != null) {
                return SourcePage(
                    books = env.books,
                    fullPage = env.fullPage,
                    nextCursor = env.nextCursor,
                    fromCache = true,
                )
            }
            throw mapFailure(e)
        }

        val books = page.items.mapNotNull(::cardFromItem)
        val hasContinuation = page.continuationHandle != null && page.items.isNotEmpty()
        val nextCursor = if (hasContinuation) (query.page + 1).toString() else null
        // fullPage is the raw source page's own continuation verdict, never filtered books.size.
        val fullPage = hasContinuation
        if (query.useQueryCache) {
            runCatching {
                searchCacheDao.upsert(
                    SearchCacheEntity(
                        key = cacheKey,
                        source = BookSource.YOUTUBE.name,
                        query = query.query,
                        resultsJson = CachedPageEnvelope.encode(json, books, fullPage, nextCursor),
                        cachedAt = System.currentTimeMillis(),
                    ),
                )
            }
        }
        return SourcePage(books = books, fullPage = fullPage, nextCursor = nextCursor)
    }

    private suspend fun searchByUrl(rawUrl: String): SourcePage = withContext(Dispatchers.IO) {
        val playlistId = YouTubeLinks.extractPlaylistId(rawUrl)
        val videoId = YouTubeLinks.extractVideoId(rawUrl)
        val isExplicitPlaylistPath = runCatching {
            rawUrl.substringBefore('?').contains("/playlist", ignoreCase = true)
        }.getOrDefault(false)

        when {
            playlistId != null && (videoId == null || isExplicitPlaylistPath) -> {
                val p = gateway.playlistPage(YouTubeLinks.playlistUrl(playlistId))
                SourcePage(
                    books = listOf(playlistCard(playlistId, p.title, p.uploaderName, p.streamCount, p.items)),
                    fullPage = false,
                    nextCursor = null,
                )
            }
            videoId != null -> {
                val info = gateway.videoInfo(videoId)
                SourcePage(books = listOf(videoCardFromInfo(info)), fullPage = false, nextCursor = null)
            }
            else -> throw YouTubeStreamUnavailableException("Unrecognized YouTube URL: $rawUrl")
        }
    }

    /** Fetches 0-based page [targetPage] of YouTube continuation search. */
    private fun fetchSearchPage(normalizedQuery: String, targetPage: Int): org.readaloud.app.data.remote.youtube.YouTubeSearchPage {
        if (targetPage == 0) {
            val p = gateway.search(normalizedQuery)
            synchronized(continuationLock) {
                if (p.continuationHandle != null) {
                    searchPageTokens["$normalizedQuery#1"] = p.continuationHandle
                    trimTokensLocked()
                } else {
                    searchPageTokens.remove("$normalizedQuery#1")
                }
            }
            return p
        }

        val cachedToken = synchronized(continuationLock) { searchPageTokens["$normalizedQuery#$targetPage"] }
        if (cachedToken != null) {
            val p = gateway.searchNext(normalizedQuery, cachedToken)
            storeNextToken(normalizedQuery, targetPage, p.continuationHandle)
            return p
        }

        // Cold token map (process restart / LRU eviction): walk from page 0 to targetPage.
        require(targetPage <= MAX_PAGE_WALK) { "YouTube page $targetPage is too deep without a session cursor" }
        val page0 = gateway.search(normalizedQuery)
        var handle = page0.continuationHandle
            ?: throw YouTubeStreamUnavailableException("YouTube pagination ended before page $targetPage")
        for (p in 1 until targetPage) {
            storeToken(normalizedQuery, p, handle)
            val next = gateway.searchNext(normalizedQuery, handle)
            handle = next.continuationHandle
                ?: throw YouTubeStreamUnavailableException("YouTube pagination ended at page $p")
        }
        storeToken(normalizedQuery, targetPage, handle)
        val result = gateway.searchNext(normalizedQuery, handle)
        storeNextToken(normalizedQuery, targetPage, result.continuationHandle)
        return result
    }

    private fun storeNextToken(query: String, currentPage: Int, nextHandle: Any?) {
        synchronized(continuationLock) {
            if (nextHandle != null) {
                searchPageTokens["$query#${currentPage + 1}"] = nextHandle
            } else {
                searchPageTokens.remove("$query#${currentPage + 1}")
            }
            trimTokensLocked()
        }
    }

    private fun storeToken(query: String, page: Int, handle: Any) {
        synchronized(continuationLock) {
            searchPageTokens["$query#$page"] = handle
            trimTokensLocked()
        }
    }

    private fun trimTokensLocked() {
        while (searchPageTokens.size > MAX_CACHED_TOKENS) {
            val eldest = searchPageTokens.keys.firstOrNull() ?: break
            searchPageTokens.remove(eldest)
        }
    }

    private fun cardFromItem(item: YouTubeListItem): Book? = when (item.kind) {
        YouTubeListKind.VIDEO -> {
            if (!item.isVideoStream || item.isShortForm || item.durationSec < MIN_SEARCH_VIDEO_SECONDS) {
                return null
            }
            if (!YouTubeLinks.VIDEO_ID_REGEX.matches(item.id)) return null
            Book(
                id = "ytv_${item.id}",
                source = BookSource.YOUTUBE,
                title = item.title.ifBlank { item.id },
                author = item.uploaderName?.takeIf { it.isNotBlank() } ?: YOUTUBE_FALLBACK_AUTHOR,
                coverUrl = YouTubeLinks.thumbnailUrl(item.id),
                durationMs = item.durationSec * 1000L,
                url = YouTubeLinks.watchUrl(item.id),
                language = null,
                narrator = null,
                narrationType = NarrationType.UNKNOWN,
            )
        }
        YouTubeListKind.PLAYLIST -> {
            if (!YouTubeLinks.PLAYLIST_ID_REGEX.matches(item.id) || item.title.isBlank()) return null
            playlistCard(item.id, item.title, item.uploaderName, item.playlistStreamCount, emptyList(), item.thumbnails)
        }
        YouTubeListKind.OTHER -> null
    }

    private fun playlistCard(
        playlistId: String,
        title: String,
        uploaderName: String?,
        streamCount: Long,
        items: List<YouTubeListItem>,
        fallbackThumbnails: List<String> = emptyList(),
    ): Book {
        val firstVideoId = items.firstOrNull { it.kind == YouTubeListKind.VIDEO && YouTubeLinks.VIDEO_ID_REGEX.matches(it.id) }?.id
        val cover = firstVideoId?.let(YouTubeLinks::thumbnailUrl)
            ?: fallbackThumbnails.firstOrNull { it.startsWith("https://i.ytimg.com/") }
            ?: items.firstOrNull { it.thumbnails.isNotEmpty() }?.thumbnails?.firstOrNull()
        val countLabel = if (streamCount > 0) streamCount else items.size
        return Book(
            id = "ytp_$playlistId",
            source = BookSource.YOUTUBE,
            title = title.ifBlank { playlistId },
            author = uploaderName?.takeIf { it.isNotBlank() } ?: YOUTUBE_FALLBACK_AUTHOR,
            description = "YouTube playlist · $countLabel videos",
            coverUrl = cover,
            durationMs = null,
            url = YouTubeLinks.playlistUrl(playlistId),
            language = null,
            narrator = null,
            narrationType = NarrationType.UNKNOWN,
        )
    }

    private fun videoCardFromInfo(info: YouTubeVideoInfo): Book = Book(
        id = "ytv_${info.id}",
        source = BookSource.YOUTUBE,
        title = info.title.ifBlank { info.id },
        author = info.uploaderName?.takeIf { it.isNotBlank() } ?: YOUTUBE_FALLBACK_AUTHOR,
        description = info.description?.trim()?.takeIf { it.isNotBlank() }?.take(MAX_DESCRIPTION_CHARS),
        coverUrl = YouTubeLinks.thumbnailUrl(info.id),
        durationMs = info.durationSec.takeIf { it > 0 }?.times(1000L),
        url = YouTubeLinks.watchUrl(info.id),
        language = null,
        narrator = null,
        narrationType = NarrationType.UNKNOWN,
        listenersCount = info.viewCount.takeIf { it >= 0 },
    )

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.YOUTUBE) { "YouTube repository cannot load $source" }
        return withContext(Dispatchers.IO) {
            try {
                when {
                    bookId.startsWith("ytp_") -> loadPlaylistDetails(bookId, bookId.removePrefix("ytp_"))
                    bookId.startsWith("ytv_") -> loadVideoDetails(bookId, bookId.removePrefix("ytv_"))
                    YouTubeLinks.VIDEO_ID_REGEX.matches(bookId) -> loadVideoDetails("ytv_$bookId", bookId)
                    else -> throw YouTubeStreamUnavailableException("Malformed YouTube book id $bookId")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RateLimitException) {
                throw e
            } catch (e: YouTubeStreamUnavailableException) {
                throw e
            } catch (e: Exception) {
                throw YouTubeStreamUnavailableException("YouTube details failed for $bookId: ${e.message}", e)
            }
        }
    }

    private suspend fun loadVideoDetails(bookId: String, videoId: String): BookDetails {
        if (!YouTubeLinks.VIDEO_ID_REGEX.matches(videoId)) {
            throw YouTubeStreamUnavailableException("Malformed video id $videoId")
        }
        val info = gateway.videoInfo(videoId)
        if (!info.isVod || info.isShortForm || info.durationSec <= 0) {
            throw YouTubeStreamUnavailableException("Video $videoId is not a completed on-demand video")
        }
        // Same track-group selector as YouTubeStreamResolver: guarantees the pinned itag's
        // byteLength matches the stream the resolver later returns (never a dub track).
        val m4a = YouTubeStreamResolver.preferredM4aVariants(info.audioStreams)
        val chosen = YouTubeLinks.PREFERRED_M4A_ITAGS.firstNotNullOfOrNull { preferred ->
            m4a.firstOrNull { it.itag == preferred }
        } ?: throw YouTubeStreamUnavailableException("Video $videoId has no progressive M4A audio")

        val sharedAudioUrl = YouTubeLinks.linkUrl(
            videoId,
            chosen.itag,
            chosen.byteLength.takeIf { it > 0 },
        )
        val totalDurationMs = info.durationSec * 1000L
        val marks = info.segments
            .map { it.copy(title = it.title.trim()) }
            .filter { it.startSec >= 0 && it.startSec < info.durationSec }
            .sortedBy { it.startSec }
            .distinctBy { it.startSec }

        val chapters: List<Chapter> = if (marks.isNotEmpty()) {
            val raw = marks.mapIndexedNotNull { index, seg ->
                val startMs = seg.startSec * 1000L
                val endMs = marks.getOrNull(index + 1)?.startSec?.times(1000L) ?: totalDurationMs
                val durationMs = endMs - startMs
                if (durationMs <= 0) return@mapIndexedNotNull null
                Chapter(
                    id = "$bookId:${seg.startSec}",
                    bookId = bookId,
                    bookSource = BookSource.YOUTUBE,
                    position = index + 1,
                    title = seg.title.ifBlank { "Chapter ${index + 1}" },
                    audioUrl = sharedAudioUrl,
                    durationMs = durationMs,
                    startOffsetMs = startMs,
                    locked = false,
                )
            }
            if (raw.isNotEmpty()) raw.mapIndexed { i, c -> c.copy(position = i + 1) } else listOf(fullLengthChapter(bookId, info.title, sharedAudioUrl, totalDurationMs))
        } else {
            listOf(fullLengthChapter(bookId, info.title, sharedAudioUrl, totalDurationMs))
        }

        val book = Book(
            id = bookId,
            source = BookSource.YOUTUBE,
            title = info.title.ifBlank { videoId },
            author = info.uploaderName?.takeIf { it.isNotBlank() } ?: YOUTUBE_FALLBACK_AUTHOR,
            description = info.description?.trim()?.takeIf { it.isNotBlank() }?.take(MAX_DESCRIPTION_CHARS),
            coverUrl = YouTubeLinks.thumbnailUrl(videoId),
            durationMs = totalDurationMs,
            url = YouTubeLinks.watchUrl(videoId),
            language = null,
            narrator = null,
            narrationType = NarrationType.UNKNOWN,
        )
        val persisted = bookCache.cache(book, chapters)
        return persisted.copy(
            book = persisted.book,
            chapters = persisted.chapters.sortedBy { it.position },
            fromCache = false,
        )
    }

    private fun fullLengthChapter(bookId: String, title: String, audioUrl: String, durationMs: Long) = Chapter(
        id = "$bookId:0",
        bookId = bookId,
        bookSource = BookSource.YOUTUBE,
        position = 1,
        title = title.ifBlank { "Full audio" },
        audioUrl = audioUrl,
        durationMs = durationMs.takeIf { it > 0 },
        startOffsetMs = 0,
        locked = false,
    )

    private suspend fun loadPlaylistDetails(bookId: String, playlistId: String): BookDetails {
        if (!YouTubeLinks.PLAYLIST_ID_REGEX.matches(playlistId)) {
            throw YouTubeStreamUnavailableException("Malformed playlist id $playlistId")
        }
        val playlistUrl = YouTubeLinks.playlistUrl(playlistId)
        val first = gateway.playlistPage(playlistUrl)
        val items = mutableListOf<YouTubeListItem>()
        var handle = first.continuationHandle
        var pages = 1
        items.addAll(first.items)
        val deadline = System.currentTimeMillis() + PLAYLIST_DETAIL_BUDGET_MS

        while (handle != null && items.size < MAX_PLAYLIST_ITEMS &&
            pages < MAX_PLAYLIST_PAGES && System.currentTimeMillis() < deadline
        ) {
            val next = gateway.playlistNextPage(playlistUrl, handle)
            items.addAll(next.items)
            pages++
            if (next.items.isEmpty()) break
            handle = next.continuationHandle
        }

        // One chapter per playable video item; skip deleted/private/0-duration, Shorts and live entries.
        val playableItems = items.filter { item ->
            item.kind == YouTubeListKind.VIDEO &&
                YouTubeLinks.VIDEO_ID_REGEX.matches(item.id) &&
                !item.isShortForm &&
                item.durationSec > 0 &&
                item.title.isNotBlank()
        }.distinctBy { it.id }

        if (playableItems.isEmpty()) {
            throw YouTubeStreamUnavailableException("Playlist $playlistId has no playable videos")
        }

        val chapters = playableItems.take(MAX_PLAYLIST_ITEMS).mapIndexed { index, item ->
            Chapter(
                id = "$bookId:${item.id}",
                bookId = bookId,
                bookSource = BookSource.YOUTUBE,
                position = index + 1,
                title = item.title,
                // itag=0 lets the resolver choose best progressive M4A (140 -> 139) with sticky pinning.
                audioUrl = YouTubeLinks.linkUrl(item.id, itag = 0),
                durationMs = item.durationSec * 1000L,
                startOffsetMs = 0,
                locked = false,
            )
        }
        val totalDurationMs = chapters.mapNotNull { it.durationMs }.sum().takeIf { it > 0 }

        val book = Book(
            id = bookId,
            source = BookSource.YOUTUBE,
            title = first.title.ifBlank { playlistId },
            author = first.uploaderName?.takeIf { it.isNotBlank() } ?: YOUTUBE_FALLBACK_AUTHOR,
            description = first.description?.trim()?.takeIf { it.isNotBlank() }?.take(MAX_DESCRIPTION_CHARS),
            coverUrl = YouTubeLinks.thumbnailUrl(playableItems.first().id),
            durationMs = totalDurationMs,
            url = playlistUrl,
            language = null,
            narrator = null,
            narrationType = NarrationType.UNKNOWN,
        )
        val persisted = bookCache.cache(book, chapters)
        return persisted.copy(
            chapters = persisted.chapters.sortedBy { it.position },
            fromCache = false,
        )
    }

    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage {
        require(source == BookSource.YOUTUBE) { "YouTube repository cannot list $source releases" }
        // Honest empty: YouTube has no trustworthy catalogue-wide newest-audiobook feed.
        return SourcePage(books = emptyList(), fullPage = false, nextCursor = null)
    }

    override fun getBookmarks(): Flow<List<Book>> =
        bookDao.observeBookmarks().map { entities -> entities.map { it.toDomain() } }

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) {
        bookDao.insertOrIgnore(book.toEntity())
        bookDao.setBookmarked(book.id, BookSource.YOUTUBE.name, bookmarked)
    }

    override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
        bookDao.getById(bookId, BookSource.YOUTUBE.name)?.toDomain()

    override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? {
        val book = bookDao.getById(bookId, BookSource.YOUTUBE.name)?.toDomain() ?: return null
        val chapters = chapterDao.getVisibleChapters(bookId, BookSource.YOUTUBE.name).map { it.toDomain() }
        return BookDetails(book = book, chapters = chapters, fromCache = true)
    }

    private fun isUrlInput(text: String): Boolean {
        val lower = text.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("youtu.be/") || lower.startsWith("youtube.com/") ||
            lower.startsWith("www.youtube.com/") || lower.startsWith("m.youtube.com/")
    }

    private fun mapFailure(e: Exception): Exception = when (e) {
        is RateLimitException -> e
        is YouTubeStreamUnavailableException -> e
        else -> YouTubeStreamUnavailableException("YouTube search failed: ${e.message}", e)
    }

    companion object {
        private const val SEARCH_CACHE_TTL_MS = 60 * 60_000L
        private const val MIN_SEARCH_VIDEO_SECONDS = 60L
        private const val MAX_CACHED_TOKENS = 200
        private const val MAX_PAGE_WALK = 10
        private const val MAX_PLAYLIST_ITEMS = 500
        private const val MAX_PLAYLIST_PAGES = 15
        private const val PLAYLIST_DETAIL_BUDGET_MS = 20_000L
        private const val MAX_DESCRIPTION_CHARS = 4_096
        private const val YOUTUBE_FALLBACK_AUTHOR = "YouTube"
    }
}
