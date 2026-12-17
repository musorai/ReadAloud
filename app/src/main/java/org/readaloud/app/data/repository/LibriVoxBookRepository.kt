package org.readaloud.app.data.repository

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.local.BookCache
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import org.readaloud.app.data.remote.librivox.toBook
import org.readaloud.app.data.remote.librivox.toBookDetails
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository
import retrofit2.HttpException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LibriVox implementation of [BookRepository] (Task 2.3).
 *
 * Search strategy (verified API behavior, see plan v4): merges `title=^{q}` prefix
 * results with `author=^{q}` results on page 0, deduped by id. Later pages paginate
 * the title query only; the ViewModel dedupes against already-shown items.
 *
 * Caching: successful searches are stored in Room with a 1-hour TTL. Offline with
 * a stale cache, the cache is served with `fromCache = true`; offline with nothing
 * cached raises [org.readaloud.app.domain.model.OfflineException] - never an empty
 * page (review remediation F5.0). Empty results (HTTP 404 with an error body) are
 * a REAL empty page and are cached too, so repeated no-hit queries don't re-hit
 * the API.
 */
@Singleton
class LibriVoxBookRepository internal constructor(
    private val api: LibriVoxApi,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val bookCache: BookCache,
    private val searchCacheDao: SearchCacheDao,
    private val networkMonitor: NetworkMonitor,
    private val json: Json,
    private val settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
    /** Review round: test seam for the author-enrichment budget. */
    private val authorEnrichmentBudgetMs: Long,
) : BookRepository {

    @Inject
    constructor(
        api: LibriVoxApi,
        bookDao: BookDao,
        chapterDao: ChapterDao,
        bookCache: BookCache,
        searchCacheDao: SearchCacheDao,
        networkMonitor: NetworkMonitor,
        json: Json,
        settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
    ) : this(
        api, bookDao, chapterDao, bookCache, searchCacheDao, networkMonitor,
        json, settingsRepository, AUTHOR_ENRICHMENT_BUDGET_MS,
    )

    /**
     * The cache stores RAW (unfiltered) results keyed by query, so changing the
     * language preference re-filters cached entries without a refetch. Filtering is
     * applied at the return boundary. LibriVox has no server-side language filter
     * (verified 2026-12-06), so this is client-side.
     *
     * F6.3 (H30): the query's language override wins over the stored preference
     * (null override = settings default; empty override = all languages), and
     * tags compare by primary subtag (DiscoveryFilters).
     */
    private suspend fun List<Book>.filtered(languageOverride: List<String>?): List<Book> {
        val settings = settingsRepository.settings.first()
        val langs = languageOverride ?: settings.preferredLanguages
        return org.readaloud.app.domain.model.DiscoveryFilters.applyBooks(
            this,
            langs,
            settings.narrationPreference,
        )
    }

    override suspend fun search(query: SearchQuery): SourcePage {
        require(query.source == BookSource.LIBRIVOX) {
            "LibriVoxBookRepository cannot search ${query.source}"
        }

        val cacheKey = cacheKey(query)
        val cached = if (query.useQueryCache) searchCacheDao.getAny(cacheKey) else null
        if (cached != null && cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
            // F5 review fix 3: the envelope carries the page's continuation
            // flags, so a cache hit keeps load-more working.
            val envelope = org.readaloud.app.data.local.CachedPageEnvelope.decode(json, cached.resultsJson)
            return SourcePage(
                books = envelope.books.filtered(query.languageOverride),
                fullPage = envelope.fullPage,
                nextCursor = envelope.nextCursor,
                fromCache = true,
            )
        }

        if (!networkMonitor.isCurrentlyOnline()) {
            // Offline short-circuit (review remediation F5.0): stale cache
            // beats an error screen, but nothing cached means an offline
            // ERROR - never an empty page that reads as "no such books".
            val stale = cached?.let {
                org.readaloud.app.data.local.CachedPageEnvelope.decode(json, it.resultsJson)
            } ?: throw org.readaloud.app.domain.model.OfflineException()
            return SourcePage(
                books = stale.books.filtered(query.languageOverride),
                fullPage = stale.fullPage,
                nextCursor = stale.nextCursor,
                fromCache = true,
            )
        }

        var partial = false
        val searchStartedAt = System.currentTimeMillis()
        val (books, fullPage) = if (query.genre != null) {
            // Genre browse: only verified-working genre names must be passed (plan Phase 2)
            val fetched = fetch {
                api.getBooks(
                    genre = query.genre,
                    limit = query.pageSize,
                    offset = query.page * query.pageSize,
                )
            }
            fetched to (fetched.size >= query.pageSize)
        } else {
            coroutineScope {
                // The title query drives the page: it lands first, whatever
                // the author query does.
                val titleDeferred = async { fetch { api.getBooks(title = "^${query.query}", limit = query.pageSize, offset = query.page * query.pageSize) } }
                // Author results only enrich the first page; deeper pagination is title-only
                val authorDeferred = if (query.page == 0) {
                    async { fetch { api.getBooks(author = "^${query.query}", limit = query.pageSize) } }
                } else {
                    null
                }
                val titleBooks = titleDeferred.await()
                // Review: the author query has been seen taking 13s+ while the
                // title query finished - letting it run unbounded pushed the
                // whole source past the federation's per-source timeout, and
                // the page was dropped entirely. The author enrichment gets
                // the remaining REPOSITORY budget minus a margin; when it
                // does not land in time it is dropped and the page is marked
                // PARTIAL (the title books still show - that is why the page
                // keeps fullPage from the raw title page, F5.0).
                val authorBooks = if (authorDeferred != null) {
                    // B2: the budget derives from the CALLER's deadline (the
                    // federation passes sourceTimeoutMs through
                    // SearchQuery.deadlineAt - streaming 30s, search 8s), so
                    // the title-only partial page is reachable under BOTH
                    // budgets. Without a deadline (direct JVM tests) the
                    // injected seam applies. Review N3: the wait is CAPPED at
                    // the deadline - never past it, even with the MIN floor.
                    val budgetDeadline = query.deadlineAt
                        ?: (searchStartedAt + authorEnrichmentBudgetMs)
                    val wait = (budgetDeadline -
                        System.currentTimeMillis() - AUTHOR_ENRICHMENT_MARGIN_MS)
                        .coerceAtLeast(MIN_AUTHOR_WAIT_MS)
                        .coerceAtMost(
                            (query.deadlineAt ?: (searchStartedAt + authorEnrichmentBudgetMs)) -
                                System.currentTimeMillis(),
                        )
                    val landed = withTimeoutOrNull(wait) {
                        authorDeferred.await()
                    }
                    if (landed == null) {
                        // Review A1: withTimeoutOrNull only stops the WAIT -
                        // the async author child keeps running and the outer
                        // coroutineScope waits for IT. Cancel the call so the
                        // search returns at the budget (the Retrofit suspend
                        // call cancels the OkHttp call).
                        authorDeferred.cancel()
                        partial = true
                        emptyList()
                    } else {
                        landed
                    }
                } else {
                    emptyList()
                }
                // fullPage is the RAW title page's fullness (review remediation
                // F5.0/F6.3 direction): the merged page shrinks on dedupe.
                (titleBooks + authorBooks).distinctBy { it.id } to (titleBooks.size >= query.pageSize)
            }
        }

        // Review A2: a PARTIAL page (the author enrichment was dropped) is
        // never cached - the envelope would serve the incomplete page as a
        // complete cache hit for the TTL. The next search re-fetches.
        if (query.useQueryCache && !partial) {
            searchCacheDao.upsert(
                SearchCacheEntity(
                    key = cacheKey,
                    source = query.source.name,
                    query = query.query,
                    resultsJson = org.readaloud.app.data.local.CachedPageEnvelope.encode(
                        json, books, fullPage,
                        if (fullPage) (query.page + 1).toString() else null,
                    ),
                    cachedAt = System.currentTimeMillis(),
                ),
            )
        }
        return SourcePage(
            books = books.filtered(query.languageOverride),
            fullPage = fullPage,
            partial = partial,
            nextCursor = if (fullPage) (query.page + 1).toString() else null,
        )
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.LIBRIVOX) { "LibriVoxBookRepository cannot load $source books" }

        // No offline fallback here (review remediation plan F2.2, A28): the
        // router owns the single fallback. A 404 (nothing matches) arrives as
        // an HttpException, not as an empty feed - map it to
        // BookNotfoundException so the router propagates a "not found" instead
        // of a bare HTTP error. Cache the successful fetch and return the
        // persisted rows (F1.3): user-owned fields, download state and local
        // paths survive.
        val feed = try {
            api.getBooks(id = bookId)
        } catch (e: HttpException) {
            if (e.code() == 404) throw BookNotfoundException(bookId) else throw e
        }
        val dto = feed.books.firstOrNull()
            ?: throw BookNotfoundException(bookId)
        val details = dto.toBookDetails()
        return bookCache.cache(details.book, details.chapters)
    }

    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage {
        require(source == BookSource.LIBRIVOX) { "LibriVoxBookRepository cannot list $source releases" }
        val cacheKey = "${BookSource.LIBRIVOX.name}:newest-curated:$page"
        val cached = searchCacheDao.getAny(cacheKey)
        if (cached != null && cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
            // F5 review fix 3: the envelope keeps the cached page's flags.
            val envelope = org.readaloud.app.data.local.CachedPageEnvelope.decode(json, cached.resultsJson)
            return SourcePage(
                books = envelope.books.filtered(languageOverride),
                fullPage = envelope.fullPage,
                nextCursor = envelope.nextCursor,
                fromCache = true,
                // The window is the UNFILTERED page (F8.4 review round): the
                // envelope stores the curated pre-language-filter set.
                windowIds = envelope.books.map { it.id },
            )
        }
        if (!networkMonitor.isCurrentlyOnline()) {
            // Offline short-circuit (review remediation F5.0): cached page or
            // an offline error, never an empty page.
            val stale = cached?.let {
                org.readaloud.app.data.local.CachedPageEnvelope.decode(json, it.resultsJson)
            } ?: throw org.readaloud.app.domain.model.OfflineException()
            return SourcePage(
                books = stale.books.filtered(languageOverride),
                fullPage = stale.fullPage,
                nextCursor = stale.nextCursor,
                fromCache = true,
                windowIds = stale.books.map { it.id },
            )
        }
        // Newest-first uploads are dominated by in-progress projects without cover
        // art; scan a wide window and curate down to books that have covers.
        // The API caps limit at 500 (1000 returns nothing).
        val raw = fetch {
            api.getBooks(
                limit = NEW_RELEASES_WINDOW,
                offset = page * NEW_RELEASES_WINDOW,
                sortOrder = "desc",
                extended = 0,
            )
        }
        // fullPage is the RAW window's fullness, judged before curation
        // (review remediation F5.0): curation legitimately shrinks a page.
        val fullPage = raw.size >= NEW_RELEASES_WINDOW
        // Cache the curated-but-unfiltered set so a language change re-filters
        // without a refetch; filtering is applied at the return boundary.
        val books = curateNewReleases(raw)
        searchCacheDao.upsert(
            SearchCacheEntity(
                key = cacheKey,
                source = BookSource.LIBRIVOX.name,
                query = "",
                resultsJson = org.readaloud.app.data.local.CachedPageEnvelope.encode(
                    json, books, fullPage,
                    if (fullPage) (page + 1).toString() else null,
                ),
                cachedAt = System.currentTimeMillis(),
            )
        )
        return SourcePage(
            books = books.filtered(languageOverride),
            fullPage = fullPage,
            nextCursor = if (fullPage) (page + 1).toString() else null,
            // `books` is the curated set BEFORE the language filter (F8.4
            // review round): the scan window must not lose what the filter
            // hides today.
            windowIds = books.map { it.id },
        )
    }

    override fun getBookmarks(): Flow<List<Book>> =
        bookDao.observeBookmarks().map { entities -> entities.map { it.toDomain() } }

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) {
        // Ensure the row exists (bookmarks can be set on never-cached search results);
        // INSERT OR IGNORE keeps an already-cached book's state intact.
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

    private suspend fun fetch(call: suspend () -> org.readaloud.app.data.remote.librivox.dto.LibriVoxFeed): List<Book> =
        try {
            call().books.map { it.toBook() }
        } catch (e: HttpException) {
            // LibriVox returns 404 + {"error": "..."} when nothing matches
            if (e.code() == 404) emptyList() else throw e
        }

    private fun deserialize(resultsJson: String): List<Book> =
        org.readaloud.app.data.local.CachedPageEnvelope.decode(json, resultsJson).books

    private fun cacheKey(query: SearchQuery): String =
        "${query.source.name}:${query.query}:${query.genre ?: "-"}:${query.page}"

    class BookNotfoundException(val bookId: String) :
        IllegalStateException("Book $bookId not found")

    private companion object {
        const val CACHE_TTL_MS = 60L * 60L * 1000L // 1 hour (plan Task 2.3)

        /**
         * Review round B2: with streaming a slow source no longer holds the
         * others, so the LibriVox budget follows ITS source budget (30s)
         * minus the 1s margin: the author query gets the remaining slice
         * after the title landed. A dropped author enrichment marks the
         * page PARTIAL; the title books keep showing.
         */
        const val AUTHOR_ENRICHMENT_BUDGET_MS = 29_000L
        const val AUTHOR_ENRICHMENT_MARGIN_MS = 1_000L
        const val MIN_AUTHOR_WAIT_MS = 500L

        /** Feed window scanned per browse page; the API rejects limits above 500. */
        const val NEW_RELEASES_WINDOW = 500
    }
}

/**
 * New-releases curation: keep only books with cover art, collapse same-title
 * duplicates (multi-version uploads of in-progress projects), cap at [limit].
 * Rationale: live probe 2026-12-05 showed only 13 of the newest 100 LibriVox
 * uploads carry cover art, and the rest include duplicate version entries.
 */
internal fun curateNewReleases(
    books: List<Book>,
    limit: Int = Int.MAX_VALUE,
): List<Book> =
    books.filter { !it.coverUrl.isNullOrBlank() }
        .distinctBy { it.title.trim().lowercase() }
        .take(limit)