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
import org.readaloud.app.domain.model.SourcePage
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
 *   excluded (findings 1-2). Per-track honesty (review remediation M9): the
 *   playable verdict, the chapter list and every duration sum use ONLY the
 *   tracks passing that check - a page with one good track among broken ones
 *   yields chapters for the good one, never chapters pointing at broken audio.
 * - Card-level prefilter: /paid/book/ cards and cards without the stats
 *   blocks are skipped before validation (the recorded corpus shows both
 *   categories lack them; validation remains the ground truth).
 * - Result contract (review remediation F5.0/F5.4): `search` and
 *   `getNewReleases` return a [SourcePage] and count failed validations -
 *   ANY failure skips the cache; ALL failed raises
 *   [KnigavuheUnavailableException]; a budget timeout returns the books
 *   validated so far with `partial = true`. An unverified book is omitted,
 *   never shown and never planned as a next volume. A failed feed/search
 *   fetch throws - a failure is never cached as an empty page.
 * - Pagination honesty (finding 10): the source page is over-fetched (bounded)
 *   until [SearchQuery.pageSize] playable books are collected; continuation
 *   travels in [SourcePage.nextCursor] (the next source page after the ones
 *   the over-fetch consumed) and [SourcePage.fullPage] (the RAW card page was
 *   full), so load-more neither skips nor repeats (review remediation M13).
 * - The validation deadline is [SearchQuery.deadlineAt] when the federation
 *   provides one (ONE budget shared across selected genres), else the
 *   repository's own per-call budget (review remediation M13).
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
    private val searchPageMemo: KnigavuheSearchPageMemo,
) : BookRepository {

    /** Verified-playable pages (F5 review fix 5): repeat validations cost no requests. */
    private val playablePageMemo = KnigavuhePlayablePageMemo()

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
        // M9: only PLAYABLE tracks carry live audio URLs - a broken track's
        // stored URL must not be refreshed with the dead one.
        KnigavuheScraper.playableTracks(page.tracks).forEach { track ->
            chapterDao.updateAudioUrl(
                chapterId = "$bookId-tr${track.id}",
                bookId = bookId,
                source = BookSource.KNIGAVUHE.name,
                audioUrl = track.url,
                resolvedAt = resolvedAt,
            )
        }
        true
    }.getOrDefault(false)

    override suspend fun search(query: SearchQuery): SourcePage {
        require(query.source == BookSource.KNIGAVUHE) {
            "KnigavuheBookRepository cannot search ${query.source}"
        }
        val cacheKey = cacheKey(query)
        (if (query.useQueryCache) searchCacheDao.getAny(cacheKey) else null)?.let { cached ->
            if (cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
                // F5 review fix 3: the cached envelope carries fullPage and the
                // cursor, so a cache hit keeps load-more working.
                val envelope = org.readaloud.app.data.local.CachedPageEnvelope.decode(json, cached.resultsJson)
                return SourcePage(
                    books = envelope.books,
                    fullPage = envelope.fullPage,
                    nextCursor = envelope.nextCursor,
                    fromCache = true,
                )
            }
        }

        val deadline = query.deadlineAt ?: (System.currentTimeMillis() + VALIDATION_BUDGET_MS)
        val fetched = fetchPlayable(query, deadline)
        // Review remediation F5.4: ANY validation failure leaves the cache
        // untouched - a partial page must not outlive the problem.
        if (query.useQueryCache && !fetched.partial) {
            searchCacheDao.upsert(
                SearchCacheEntity(
                    key = cacheKey,
                    source = BookSource.KNIGAVUHE.name,
                    query = query.query,
                    resultsJson = org.readaloud.app.data.local.CachedPageEnvelope.encode(
                        json, fetched.books, fetched.fullPage, fetched.nextCursor,
                    ),
                    cachedAt = System.currentTimeMillis(),
                ),
            )
        }
        return SourcePage(
            books = fetched.books,
            fullPage = fetched.fullPage,
            partial = fetched.partial,
            nextCursor = fetched.nextCursor,
        )
    }

    /**
     * One outcome of the over-fetch loop: the validated books, whether the
     * RAW card page was full, whether validation left gaps, and the
     * continuation cursor.
     */
    private class FetchedBooks(
        val books: List<Book>,
        val fullPage: Boolean,
        val partial: Boolean,
        val nextCursor: String?,
    )

    /**
     * Over-fetch loop (finding 10): source pages are ~10 cards; exclusions
     * shrink them. Keep paging (bounded to [MAX_PAGES_PER_CALL]) until
     * [SearchQuery.pageSize] playable books are collected or the source is
     * exhausted (short card page). Validation failures stop the loop with
     * `partial` (F5.4) and never advance the cursor through a broken region.
     */
    private suspend fun fetchPlayable(query: SearchQuery, deadline: Long): FetchedBooks {
        val collected = mutableListOf<Book>()
        val seen = mutableSetOf<String>()
        var page = query.page
        var pagesTried = 0
        var fullPage = false
        var partial = false
        var exhausted = false
        while (collected.size < query.pageSize && pagesTried < MAX_PAGES_PER_CALL) {
            val cards = catching {
                when {
                    query.genre != null -> scraper.genre(query.genre, page)
                    query.query.isBlank() -> scraper.recentReleases().map { it.toCard() }
                    else -> scraper.search(query.query, page).also {
                        // M13: entity search reuses the parsed first search page.
                        if (query.useQueryCache && page == 0) searchPageMemo.put(query.query, it)
                    }
                }
            }.fold(
                onSuccess = { it },
                onFailure = { t ->
                    // The card page itself failed (outage, protection): the
                    // source is unavailable - never a silently empty page.
                    throw KnigavuheUnavailableException(
                        "Knigavuhe listing failed: ${t.message}",
                    )
                },
            )
            pagesTried++
            if (cards.isEmpty()) {
                exhausted = true
                break // source exhausted
            }
            fullPage = cards.size >= CARD_PAGE_SIZE
            val validation = validateAndMap(cards, deadline)
            if (validation.allFailed) {
                if (collected.isEmpty()) {
                    throw KnigavuheUnavailableException("Knigavuhe validation failed for every candidate")
                }
                // Earlier pages produced books; this page is lost. Return them,
                // honestly partial, without a continuation (F5.4).
                partial = true
                fullPage = false
                exhausted = true
                break
            }
            if (validation.incomplete) {
                partial = true
                exhausted = true // stop paging a source that is struggling
            }
            for ((card, page) in validation.entries) {
                val book = card.toBook(page)
                if (seen.add("${book.source.name}:${book.id}")) collected.add(book)
            }
            if (cards.size < CARD_PAGE_SIZE) {
                exhausted = true // short page: the source has no more
                break
            }
            page++
        }
        return FetchedBooks(
            // F5 review fix 9: EVERYTHING validated in the loop is returned.
            // The old collected.take(pageSize) silently dropped the extra
            // validated books while the cursor had already skipped their
            // source pages - they could never be shown again.
            books = collected,
            fullPage = fullPage && !partial && !exhausted,
            partial = partial,
            // When the loop exits healthy, [page] already points at the next
            // unread source page; a broken or exhausted source has no cursor.
            nextCursor = if (fullPage && !partial && !exhausted) page.toString() else null,
        )
    }

    /**
     * One validation batch's outcome (review remediation F5.4): the
     * (card, parsed page) pairs whose pages were fetched, parsed and verified
     * playable; [incomplete] when at least one candidate could not be
     * validated in budget; [allFailed] when NO candidate could (throttling or
     * a dead edge). Budget EXHAUSTION is [incomplete], never [allFailed]
     * (F5 review fix 1): a slow page is a partial page, not an unavailable
     * source.
     */
    private class Validation(
        val entries: List<Pair<KnigavuheSearchResult, KnigavuheBookPage>>,
        val incomplete: Boolean,
        val allFailed: Boolean,
    )

    /** Per-call cap on entity/validation fetches (F5 review fix 5). */
    private suspend fun validateAndMap(
        cards: List<KnigavuheSearchResult>,
        deadline: Long,
    ): Validation = validateAndMap(cards, deadline, candidates_cap = MAX_VALIDATION_CANDIDATES)

    private suspend fun validateAndMap(
        cards: List<KnigavuheSearchResult>,
        deadline: Long,
        candidates_cap: Int,
    ): Validation {
        val prefiltered = cards.filter { !it.paid && it.hasStatsBlock }
        val candidates = prefiltered.take(candidates_cap)
        // Review round 2, item 13: cards beyond the per-call cap are
        // UNVALIDATED, and the page is honest about the gap.
        val droppedByCap = prefiltered.size - candidates.size
        if (candidates.isEmpty()) return Validation(emptyList(), incomplete = droppedByCap > 0, allFailed = false)
        val remaining = deadline - System.currentTimeMillis()
        if (remaining <= 0) {
            // Budget already gone: nothing validated in this batch - a PARTIAL
            // outcome, never an unavailable one (F5 review fix 1).
            return Validation(emptyList(), incomplete = true, allFailed = false)
        }
        // The batch returns whatever arrived within the budget; URLs that
        // were never attempted are absent, attempted-but-failed URLs carry ""
        // (F5 review fix 1). Verified-playable pages reuse the memo, so
        // repeat validations (Home's continue-series refresh) cost no
        // requests (F5 review fix 5).
        val memoHits = mutableListOf<Pair<KnigavuheSearchResult, KnigavuheBookPage>>()
        val toFetch = mutableListOf<KnigavuheSearchResult>()
        for (card in candidates) {
            val cachedPage = playablePageMemo.get(card.bookId)
            if (cachedPage != null) {
                memoHits.add(card to cachedPage)
            } else {
                toFetch.add(card)
            }
        }
        val pages: Map<String, String> =
            httpClient.fetchHtmlBatch(toFetch.map { it.url }, deadlineAt = deadline)
        val entries = mutableListOf<Pair<KnigavuheSearchResult, KnigavuheBookPage>>()
        entries.addAll(memoHits)
        var failures = 0
        var missing = 0 // never attempted: the budget ran out mid-batch
        for (card in toFetch) {
            if (!pages.containsKey(card.url)) {
                missing++
                continue
            }
            val html = pages[card.url]
            if (html.isNullOrEmpty()) {
                failures++ // attempted and failed: unvalidated
                continue
            }
            val page = catching { scraper.parseBookPage(html, card.url) }.getOrNull()
                ?: run { failures++; continue } // unparseable page: unvalidated
            if (!page.playable) continue // verified NOT playable: a real exclusion
            playablePageMemo.put(card.bookId, page)
            entries.add(card to page)
        }
        val incomplete = failures > 0 || missing > 0 || droppedByCap > 0
        // allFailed only when EVERY candidate was attempted and none
        // validated - a genuine dead edge, not a budget cut.
        val allFailed = missing == 0 && toFetch.isNotEmpty() && failures == toFetch.size &&
            memoHits.isEmpty()
        return Validation(
            entries = entries,
            incomplete = incomplete,
            allFailed = allFailed,
        )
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
        // on every detail load (finding 17); M9 - only playable tracks become
        // chapters, so a broken track never points playback at dead audio. A
        // non-playable page yields no chapters: the record exists, the audio
        // does not, and nothing implies it is playable.
        val playable = KnigavuheScraper.playableTracks(page.tracks)
        val chapters = if (page.playable) {
            playable.mapIndexed { index, track ->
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
        val freshRating = book.rating?.takeIf { it > 0.0 && it <= 5.0 }
        val freshBook = persisted.book.copy(
            rating = freshRating,
            ratingCount = if (freshRating != null) book.ratingCount?.takeIf { it > 0 } else null,
        )
        return if (page.playable) {
            persisted.copy(book = freshBook)
        } else {
            BookDetails(book = freshBook, chapters = emptyList())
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
     * page > 0 is an empty page with no cursor. Author parsing splits the
     * feed's "Author - Title" format at the first separator (documented
     * limitation: a title containing " - " after the author still splits
     * correctly at the FIRST one; a title without the separator leaves the
     * author unknown). A failed feed fetch throws (review remediation F5.0,
     * F8.2 support) - never a cached empty page.
     */
    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage {
        require(source == BookSource.KNIGAVUHE) { "KnigavuheBookRepository cannot list $source releases" }
        if (page > 0) return SourcePage(books = emptyList())
        val cacheKey = "${BookSource.KNIGAVUHE.name}:rss:$page"
        searchCacheDao.getAny(cacheKey)?.let { cached ->
            if (cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
                // F5 review fix 3: the envelope keeps the cached page's flags.
                val envelope = org.readaloud.app.data.local.CachedPageEnvelope.decode(json, cached.resultsJson)
                return SourcePage(
                    books = envelope.books,
                    fullPage = envelope.fullPage,
                    nextCursor = envelope.nextCursor,
                    fromCache = true,
                )
            }
        }
        val items = catching { scraper.recentReleases() }.fold(
            onSuccess = { it },
            onFailure = { t ->
                httpClient.invalidateSession()
                throw t
            },
        )
        val cards = items.map { it.toCard() }
        val validation = validateAndMap(cards, System.currentTimeMillis() + VALIDATION_BUDGET_MS)
        if (validation.allFailed) {
            throw KnigavuheUnavailableException("Knigavuhe validation failed for every feed item")
        }
        val books = validation.entries.map { (card, page) -> card.toBook(page) }
        // F5.4: any validation failure skips the cache; the validated books
        // come back with partial = true.
        if (!validation.incomplete) {
            searchCacheDao.upsert(
                SearchCacheEntity(
                    key = cacheKey,
                    source = BookSource.KNIGAVUHE.name,
                    query = "",
                    resultsJson = org.readaloud.app.data.local.CachedPageEnvelope.encode(
                        json, books, false, null,
                    ),
                    cachedAt = System.currentTimeMillis(),
                ),
            )
        }
        return SourcePage(
            books = books,
            fullPage = false, // the feed has no pages
            partial = validation.incomplete,
            nextCursor = null,
        )
    }

    /**
     * Entity-page listing (review remediation F5.4): the search path's exact
     * rule - card prefilter plus validation within the budget. Rows not
     * validated are OMITTED (never shown, never planned as a next volume);
     * [KnigavuheUnavailableException] when nothing validates. Returns the
     * validated (card, page) pairs so the caller keeps the card-level fields
     * (e.g. the verbatim series position label) alongside the verified page,
     * AND the incomplete verdict (review round 2, item 13): candidates beyond
     * the per-call cap (or lost to the budget) are unvalidated, and the page
     * is honest about it.
     */
    class ValidatedEntityEntries(
        val entries: List<Pair<KnigavuheSearchResult, KnigavuheBookPage>>,
        val incomplete: Boolean,
    )

    suspend fun validatedEntityEntries(
        cards: List<KnigavuheSearchResult>,
    ): ValidatedEntityEntries {
        val validation = validateAndMap(cards, System.currentTimeMillis() + VALIDATION_BUDGET_MS)
        if (validation.allFailed) {
            throw KnigavuheUnavailableException("Knigavuhe validation failed for every candidate")
        }
        return ValidatedEntityEntries(validation.entries, validation.incomplete)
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
        rating = page?.rating?.takeIf { it > 0.0 && it <= 5.0 },
        ratingCount = page?.ratingCount?.takeIf { it > 0 },
        url = url,
        durationMs = page?.let { p ->
            // M9: durations sum the PLAYABLE tracks only.
            KnigavuheScraper.playableTracks(p.tracks)
                .mapNotNull { it.durationSec?.times(1000)?.toLong() }.sum().takeIf { it > 0 }
        } ?: durationMs,
        language = "ru",
        languageNative = "Русский",
        narrator = page?.let { p -> firstReader(p) } ?: narrator,
        seriesName = page?.seriesName ?: seriesName,
        seriesId = page?.seriesId ?: seriesId,
        addedAt = page?.addedAtMs,
    )

    private fun firstReader(page: KnigavuheBookPage): String? =
        KnigavuheScraper.playableTracks(page.tracks).firstNotNullOfOrNull { track ->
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
            durationMs = KnigavuheScraper.playableTracks(tracks)
                .mapNotNull { it.durationSec?.times(1000)?.toLong() }
                .sum().takeIf { it > 0 } ?: cached?.durationMs,
            url = url,
            language = "ru",
            languageNative = "Русский",
            narrator = firstReader(this),
            seriesName = seriesName,
            seriesId = seriesId,
            addedAt = addedAtMs,
            rating = rating,
            ratingCount = ratingCount,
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
        /** Per-call cap on entity/validation fetches (F5 review fix 5): a
     *  runaway page cannot turn into unbounded requests; the observed series
     *  sizes (largest fixture: 25 cards) stay inside it. */
    private const val MAX_VALIDATION_CANDIDATES = 30
    const val CACHE_TTL_MS = 60L * 60L * 1000L // 1 hour (akniga parity)
        const val CARD_PAGE_SIZE = 10 // observed source page size (fixtures 2026-12-07)
        const val MAX_PAGES_PER_CALL = 3 // bounded over-fetch (finding 10)
        /**
         * Validation budget per search/feed call when the query carries none
         * (findings 2, K0.6, review remediation M13): measured book-page
         * fetches are ~0.4s at concurrency 5, so 6s covers the over-fetch
         * loop with wide margin; exhaustion means throttling.
         */
        const val VALIDATION_BUDGET_MS = 6_000L
    }
}
