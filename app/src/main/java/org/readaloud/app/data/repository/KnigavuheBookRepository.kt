package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.local.BookCache
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.remote.knigavuhe.KnigavuheBookPage
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.data.remote.knigavuhe.KnigavuheSearchResult
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.util.catching
import java.io.IOException

/**
 * Knigavuhe (Книга в Ухе) provider, Knigavuhe provider design 3-5.
 *
 * Honesty rules enforced here (owner decisions + review findings):
 * - ONLY books that host playable audio on Knigavuhe enter discovery: a book
 *   is playable when its page carries a track block with at least one track
 *   whose URL matches the CDN audio pattern and error == 0. Paid books
 *   (Litres audiotrial URLs) and intro-only pages (no track block) are
 *   excluded (findings 1-2).
 * - Card-level prefilter: /paid/book/ cards and cards without the stats
 *   blocks are skipped before validation (the recorded corpus shows both
 *   categories lack them; validation remains the ground truth).
 * - Pagination honesty (finding 10): the source page is over-fetched (bounded)
 *   until [SearchQuery.pageSize] playable books are collected, because the
 *   federation computes fullPage AFTER filtering.
 * - Chapter ids are NAMESPACED "{slug}-tr{trackId}" (finding 16: the chapters
 *   table PKs on id alone and LibriVox chapter ids are numeric).
 * - Audio URLs rotate (~61h): details re-fetch the page per load and upsert
 *   fresh chapter URLs; downloads refresh via ChapterDownloadWorker's
 *   repository path (K4).
 * - Failures raise [KnigavuheUnavailableException] (IOException): the
 *   federation reports the source, other sources survive; the detail screen
 *   offers the browser fallback (finding 12).
 */
@Singleton
class KnigavuheBookRepository @Inject constructor(
    private val scraper: KnigavuheScraper,
    private val httpClient: KnigavuheHttpClient,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val bookCache: BookCache,
    private val searchCacheDao: SearchCacheDao,
    private val json: Json,
) : BookRepository {

    class KnigavuheUnavailableException(message: String) : IOException(message)

    /**
     * Re-fetches the book page and applies the fresh chapter URLs to the
     * stored rows with the TARGETED [ChapterDao.updateAudioUrl] (the CDN
     * rotates them, ~61h window - review finding 17; review remediation plan
     * F1.4). Deliberately not the full details re-cache: a download in flight
     * must not have its chapter rows rewritten or stale ones deleted around
     * it, only the URL refreshed. Called before a copy and by the download
     * worker's rotated-URL refresh; failures return false and callers fall
     * back to the existing policy.
     */
    suspend fun refreshChapterUrls(bookId: String): Boolean = catching {
        val url = bookDao.getById(bookId, BookSource.KNIGAVUHE.name)?.sourceUrl
            ?: "${scraper.baseUrl}/book/$bookId/"
        val page = try {
            scraper.bookPage(url)
        } catch (e: KnigavuheHttpClient.KnigavuheException) {
            // The fetch may have failed because the session is stale; reset
            // it so the next attempt starts fresh, and report the refresh as
            // failed (callers fall back to the existing policy).
            httpClient.invalidateSession()
            return@catching false
        }
        val resolvedAt = System.currentTimeMillis()
        page.tracks.forEach { track ->
            chapterDao.updateAudioUrl("$bookId-tr${track.id}", track.url, resolvedAt)
        }
        true
    }.getOrDefault(false)

    override suspend fun search(query: SearchQuery): List<Book> {
        require(query.source == BookSource.KNIGAVUHE) {
            "KnigavuheBookRepository cannot search ${query.source}"
        }
        val cacheKey = cacheKey(query)
        searchCacheDao.getAny(cacheKey)?.let { cached ->
            if (cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
                return deserialize(cached.resultsJson)
            }
        }

        val books = fetchPlayable(query)
        searchCacheDao.upsert(
            SearchCacheEntity(
                key = cacheKey,
                source = BookSource.KNIGAVUHE.name,
                query = query.query,
                resultsJson = json.encodeToString(ListSerializer(Book.serializer()), books),
                cachedAt = System.currentTimeMillis(),
            ),
        )
        return books
    }

    /**
     * Over-fetch loop (finding 10): source pages are ~10 cards; exclusions
     * shrink them. Keep paging (bounded to [MAX_PAGES_PER_CALL]) until
     * [SearchQuery.pageSize] playable books are collected or the source is
     * exhausted (short card page).
     */
    private suspend fun fetchPlayable(query: SearchQuery): List<Book> {
        val collected = mutableListOf<Book>()
        val seen = mutableSetOf<String>()
        var page = query.page
        var pagesTried = 0
        val deadline = System.currentTimeMillis() + VALIDATION_BUDGET_MS
        while (collected.size < query.pageSize && pagesTried < MAX_PAGES_PER_CALL) {
            val cards = when {
                query.genre != null -> scraper.genre(query.genre, page)
                query.query.isBlank() -> scraper.recentReleases().map { it.toCard() }
                else -> scraper.search(query.query, page)
            }
            pagesTried++
            if (cards.isEmpty()) break // source exhausted
            val playable = validateAndMap(cards, deadline)
            for (book in playable) {
                if (seen.add("${book.source.name}:${book.id}")) collected.add(book)
            }
            if (cards.size < CARD_PAGE_SIZE) break // short page: the source has no more
            page++
        }
        return collected.take(query.pageSize)
    }

    /**
     * Ground-truth validation (findings 1-2): fetch the candidate book pages
     * with the concurrency-capped batch and keep only pages whose tracks carry
     * a CDN audio URL. Budget exhausted = the site is throttling: raise the
     * unavailable exception so the federation reports the source honestly
     * (never silently include unvalidated books).
     */
    private suspend fun validateAndMap(
        cards: List<KnigavuheSearchResult>,
        deadline: Long,
    ): List<Book> {
        val candidates = cards.filter { !it.paid && it.hasStatsBlock }
        if (candidates.isEmpty()) return emptyList()
        val remaining = deadline - System.currentTimeMillis()
        val pages = if (remaining <= 0) {
            throw KnigavuheUnavailableException("Knigavuhe validation budget exhausted")
        } else {
            withTimeoutOrNull(remaining) {
                httpClient.fetchHtmlBatch(candidates.map { it.url })
            } ?: throw KnigavuheUnavailableException("Knigavuhe validation timed out")
        }
        val books = mutableListOf<Book>()
        for (card in candidates) {
            val html = pages[card.url] ?: continue // failed fetch: unvalidated, excluded
            val page = catching { scraper.parseBookPage(html, card.url) }.getOrNull() ?: continue
            if (!page.playable) continue
            books.add(card.toBook(page))
        }
        return books
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.KNIGAVUHE) { "KnigavuheBookRepository cannot load $source books" }
        val cachedBook = bookDao.getById(bookId, source.name)
        val url = cachedBook?.sourceUrl ?: "${scraper.baseUrl}/book/$bookId/"
        val page = try {
            scraper.bookPage(url)
        } catch (e: KnigavuheHttpClient.KnigavuheException) {
            httpClient.invalidateSession()
            throw KnigavuheUnavailableException("knigavuhe.org is unavailable: ${e.message}")
        }
        val book = page.toBook(cachedBook)
        // Chapters: namespaced ids (finding 16); fresh URLs replace rotated ones
        // on every detail load (finding 17). A non-playable page yields no
        // chapters: the record exists, the audio does not, and nothing implies
        // it is playable.
        val chapters = if (page.playable) {
            page.tracks.mapIndexed { index, track ->
                Chapter(
                    id = "$bookId-tr${track.id}",
                    bookId = bookId,
                    bookSource = BookSource.KNIGAVUHE,
                    position = index + 1,
                    title = track.title.ifBlank { "Chapter ${index + 1}" },
                    audioUrl = track.url,
                    durationMs = track.durationSec?.times(1000)?.toLong(),
                    startOffsetMs = 0,
                )
            }
        } else {
            emptyList()
        }
        // Cache and return the persisted rows (F1.3): user-owned fields and
        // download state survive the re-cache. An empty (non-playable) chapter
        // list is a no-op in the cache: existing rows stay. A page that is no
        // longer playable shows NO chapters (the stored rows keep dead URLs);
        // the persisted rows remain untouched in the database.
        val persisted = bookCache.cache(book, chapters)
        return if (page.playable) {
            persisted
        } else {
            BookDetails(book = persisted.book, chapters = emptyList())
        }
    }

    override fun getBookmarks(): Flow<List<Book>> =
        bookDao.observeBookmarks().map { entities -> entities.map { it.toDomain() } }

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) {
        // Ensure the row exists; INSERT OR IGNORE keeps an already-cached book's state.
        bookDao.insertOrIgnore(book.toEntity())
        bookDao.setBookmarked(book.id, book.source.name, bookmarked)
    }

    override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
        bookDao.getById(bookId, source.name)?.toDomain()

    override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? {
        val book = bookDao.getById(bookId, source.name)?.toDomain() ?: return null
        val chapters = chapterDao.getVisibleChapters(bookId, source.name).map { it.toDomain() } // visible only: stale kept rows excluded (findings 5/6)
        return BookDetails(book = book, chapters = chapters)
    }

    /**
     * Recent additions from the RSS feed (no catalogue pages exist beyond it).
     * Items are subject to the same playable ground truth (finding 11): each
     * item's book page is validated within the budget. The feed has no pages:
     * page > 0 is empty. Author parsing splits the feed's "Author - Title"
     * format at the first separator (documented limitation: a title containing
     * " - " after the author still splits correctly at the FIRST one; a title
     * without the separator leaves the author unknown).
     */
    override suspend fun getNewReleases(source: BookSource, page: Int): List<Book> {
        require(source == BookSource.KNIGAVUHE) { "KnigavuheBookRepository cannot list $source releases" }
        if (page > 0) return emptyList()
        val cacheKey = "${BookSource.KNIGAVUHE.name}:rss:$page"
        searchCacheDao.getAny(cacheKey)?.let { cached ->
            if (cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
                return deserialize(cached.resultsJson)
            }
        }
        val items = catching { scraper.recentReleases() }.getOrDefault(emptyList())
        val cards = items.map { it.toCard() }
        val books = validateAndMap(cards, System.currentTimeMillis() + VALIDATION_BUDGET_MS)
        searchCacheDao.upsert(
            SearchCacheEntity(
                key = cacheKey,
                source = BookSource.KNIGAVUHE.name,
                query = "",
                resultsJson = json.encodeToString(ListSerializer(Book.serializer()), books),
                cachedAt = System.currentTimeMillis(),
            ),
        )
        return books
    }

    // --- Mappings ---

    private fun KnigavuheSearchResult.toBook(page: KnigavuheBookPage? = null): Book = Book(
        id = bookId,
        source = BookSource.KNIGAVUHE,
        title = page?.title ?: title,
        author = page?.author?.takeIf { it.isNotBlank() } ?: author,
        genre = page?.genre ?: genre,
        description = page?.description ?: description,
        coverUrl = page?.coverUrl ?: coverUrl,
        url = url,
        durationMs = page?.let { p ->
            p.tracks.mapNotNull { it.durationSec?.times(1000)?.toLong() }.sum().takeIf { it > 0 }
        } ?: durationMs,
        language = "ru",
        languageNative = "Русский",
        narrator = page?.let { p -> firstReader(p) } ?: narrator,
        seriesName = page?.seriesName ?: seriesName,
        seriesId = page?.seriesId ?: seriesId,
        addedAt = page?.addedAtMs,
    )

    private fun firstReader(page: KnigavuheBookPage): String? =
        page.tracks.firstNotNullOfOrNull { track ->
            track.playerReaders?.split(",")?.map { it.trim() }?.firstOrNull()?.ifBlank { null }
        }

    private fun KnigavuheBookPage.toBook(cached: org.readaloud.app.data.local.db.entity.BookEntity?): Book =
        Book(
            id = bookId,
            source = BookSource.KNIGAVUHE,
            title = title ?: cached?.title ?: bookId,
            author = author ?: cached?.author.orEmpty(),
            genre = genre ?: cached?.genre,
            description = description ?: cached?.description,
            coverUrl = coverUrl ?: cached?.coverUrl,
            durationMs = tracks.mapNotNull { it.durationSec?.times(1000)?.toLong() }
                .sum().takeIf { it > 0 } ?: cached?.durationMs,
            url = url,
            language = "ru",
            languageNative = "Русский",
            narrator = firstReader(this),
            seriesName = seriesName,
            seriesId = seriesId,
            addedAt = addedAtMs,
        )

    /** RSS item -> card shape so the feed flows through the same validation. */
    private fun org.readaloud.app.data.remote.knigavuhe.KnigavuheRssItem.toCard(): KnigavuheSearchResult {
        val slug = bookUrl.trim('/').substringAfterLast('/')
        val parts = rawTitle.split(" - ", limit = 2)
        return KnigavuheSearchResult(
            bookId = slug,
            url = bookUrl,
            title = if (parts.size == 2) parts[1] else rawTitle,
            author = if (parts.size == 2) parts[0] else "",
            genre = null,
            narrator = null,
            seriesId = null,
            seriesName = null,
            durationMs = null,
            coverUrl = null,
            description = description,
            // Feed cards carry no stats information: validation is the gate.
            hasStatsBlock = true,
            paid = false,
        )
    }

    private fun deserialize(resultsJson: String): List<Book> =
        json.decodeFromString(ListSerializer(Book.serializer()), resultsJson)

    private fun cacheKey(query: SearchQuery): String =
        "${query.source.name}:${query.query}:${query.genre ?: "-"}:${query.page}"

    private companion object {
        const val CACHE_TTL_MS = 60L * 60L * 1000L // 1 hour (akniga parity)
        const val CARD_PAGE_SIZE = 10 // observed source page size (fixtures 2026-12-07)
        const val MAX_PAGES_PER_CALL = 3 // bounded over-fetch (finding 10)
        /**
         * Validation budget per search/feed call (findings 2, K0.6): measured
         * book-page fetches are ~0.4s at concurrency 5, so 6s covers the
         * over-fetch loop with wide margin; exhaustion means throttling.
         */
        const val VALIDATION_BUDGET_MS = 6_000L
    }
}