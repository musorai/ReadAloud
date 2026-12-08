package org.readaloud.app.data.repository

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
class LibriVoxBookRepository @Inject constructor(
    private val api: LibriVoxApi,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val bookCache: BookCache,
    private val searchCacheDao: SearchCacheDao,
    private val networkMonitor: NetworkMonitor,
    private val json: Json,
    private val settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
) : BookRepository {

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
        val cached = searchCacheDao.getAny(cacheKey)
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
                val titleDeferred = async { fetch { api.getBooks(title = "^${query.query}", limit = query.pageSize, offset = query.page * query.pageSize) } }
                // Author results only enrich the first page; deeper pagination is title-only
                val authorDeferred = if (query.page == 0) {
                    async { fetch { api.getBooks(author = "^${query.query}", limit = query.pageSize) } }
                } else {
                    null
                }
                val titleBooks = titleDeferred.await()
                val authorBooks = authorDeferred?.await().orEmpty()
                // fullPage is the RAW title page's fullness (review remediation
                // F5.0/F6.3 direction): the merged page shrinks on dedupe.
                (titleBooks + authorBooks).distinctBy { it.id } to (titleBooks.size >= query.pageSize)
            }
        }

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
            )
        )
        return SourcePage(
            books = books.filtered(query.languageOverride),
            fullPage = fullPage,
            nextCursor = if (fullPage) (query.page + 1).toString() else null,
        )
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.LIBRIVOX) { "LibriVoxBookRepository cannot load $source books" }

        if (networkMonitor.isCurrentlyOnline()) {
            try {
                val feed = api.getBooks(id = bookId)
                val dto = feed.books.firstOrNull()
                    ?: throw BookNotfoundException(bookId)
                val details = dto.toBookDetails()
                // Cache for offline detail viewing and return the persisted
                // rows (F1.3): user-owned fields and download state survive.
                return bookCache.cache(details.book, details.chapters)
            } catch (e: IOException) {
                // fall through to cache
            }
        }

        // Offline fallback: cached book + chapters
        val cachedBook = bookDao.getById(bookId, source.name)?.toDomain()
            ?: throw BookNotfoundException(bookId)
        val cachedChapters = chapterDao.getChapters(bookId, source.name).map { it.toDomain() }
        return BookDetails(book = cachedBook, chapters = cachedChapters)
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
        val chapters = chapterDao.getChapters(bookId, source.name).map { it.toDomain() }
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

    class BookNotfoundException(bookId: String) :
        IllegalStateException("Book $bookId not found")

    private companion object {
        const val CACHE_TTL_MS = 60L * 60L * 1000L // 1 hour (plan Task 2.3)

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