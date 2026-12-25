package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.Flow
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
import org.readaloud.app.data.remote.akniga.AknigaBookData
import org.readaloud.app.data.remote.akniga.AknigaHttpClient
import org.readaloud.app.data.remote.akniga.AknigaScraper
import org.readaloud.app.data.remote.akniga.AknigaSearchResult
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.util.catching
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * akniga.org implementation of [BookRepository] (Phase 5).
 *
 * Search scrapes /search/books/ (or /updated/ for new releases) and caches results
 * in Room with a 1-hour TTL, mirroring the LibriVox repository. Book details combine:
 * - JSON-LD metadata from the book page (title, author, genre, description, cover)
 * - the token flow (chapters + decrypted single-file audio URL)
 *
 * Chapters are time offsets inside ONE MP3 per book (see docs/akniga-token-flow.md);
 * each Chapter carries startOffsetMs.
 *
 * Result contract (review remediation F5.0, findings B3/B4): `search` and
 * `getNewReleases` return a [SourcePage]; a failed fetch throws after the
 * session is invalidated (review remediation F5.3: any non-cancellation
 * failure resets the akniga session, so the next call starts fresh) - no
 * failure is cached as an empty page, and a cached page reports
 * `fromCache = true`.
 *
 * When the token flow or decryption fails, [getBookDetails] throws
 * [AknigaUnavailableException] so the UI can offer the browser fallback.
 */
@Singleton
class AknigaBookRepository @Inject constructor(
    private val scraper: AknigaScraper,
    private val httpClient: AknigaHttpClient,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val bookCache: BookCache,
    private val searchCacheDao: SearchCacheDao,
    private val json: Json,
) : BookRepository {

    class AknigaUnavailableException(message: String) : IOException(message)

    override suspend fun search(query: SearchQuery): SourcePage {
        require(query.source == BookSource.AKNINGA) {
            "AknigaBookRepository cannot search ${query.source}"
        }

        val cacheKey = cacheKey(query)
        val cached = if (query.useQueryCache) searchCacheDao.getAny(cacheKey) else null
        if (cached != null && cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
            // F5 review fix 3: the envelope carries the page's continuation
            // flags, so a cache hit keeps load-more working.
            val envelope = org.readaloud.app.data.local.CachedPageEnvelope.decode(json, cached.resultsJson)
            return SourcePage(
                books = envelope.books,
                fullPage = envelope.fullPage,
                nextCursor = envelope.nextCursor,
                fromCache = true,
            )
        }

        val listing = catching {
            if (query.genre != null) {
                // For akniga, genre carries the section slug (e.g. "fantasy")
                scraper.getSection(query.genre, query.page)
            } else if (query.query.isBlank()) {
                scraper.getUpdated(query.page)
            } else {
                scraper.search(query.query, query.page)
            }
        }.fold(
            onSuccess = { it },
            onFailure = { t ->
                // Review remediation F5.3 + F5 review fix 13: a
                // NON-cancellation failure resets the session. The
                // federation's outer withTimeout also lands here (as a
                // TimeoutCancellationException captured by catching) - a slow
                // page must not wipe the session, only the listener's real
                // cancellation and genuine failures may.
                if (t !is kotlin.coroutines.cancellation.CancellationException) {
                    httpClient.invalidateSession()
                }
                throw t
            },
        )

        val books = listing.results.map { it.toBook() }
        if (query.useQueryCache) searchCacheDao.upsert(
            SearchCacheEntity(
                key = cacheKey,
                source = query.source.name,
                query = query.query,
                resultsJson = org.readaloud.app.data.local.CachedPageEnvelope.encode(
                    json, books, listing.fullPage,
                    if (listing.fullPage) (query.page + 1).toString() else null,
                ),
                cachedAt = System.currentTimeMillis(),
            )
        )
        return SourcePage(
            books = books,
            fullPage = listing.fullPage,
            nextCursor = if (listing.fullPage) (query.page + 1).toString() else null,
        )
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.AKNINGA) { "AknigaBookRepository cannot load $source books" }

        val cachedBook = bookDao.getById(bookId, source.name)

        // 1. Token flow: chapters + audio URL. Referer: book page when known,
        // else this client's site base.
        val bookData: AknigaBookData = catching {
            httpClient.getBookData(bookId, referer = cachedBook?.sourceUrl ?: httpClient.baseUrl)
        }.fold(
            onSuccess = { it },
            onFailure = { t ->
                httpClient.invalidateSession()
                if (t is AknigaHttpClient.AknigaException) {
                    throw AknigaUnavailableException("akniga.org is unavailable: ${t.message}")
                }
                throw t
            },
        )

        if (bookData.audioUrl == null) {
            // The session cannot produce audio (rotated keys): reset it so the
            // next attempt starts fresh, then fail into the browser fallback.
            httpClient.invalidateSession()
            throw AknigaUnavailableException("Could not decrypt audio URL (site may have rotated keys)")
        }

        // 2. Metadata: JSON-LD when we know the book URL. Review remediation
        // M11 (first-open metadata): a book opened for the FIRST time has no
        // cached row, and bookData carries the page URL - use it instead of
        // skipping metadata until the second open.
        val bookUrl = cachedBook?.sourceUrl ?: bookData.bookUrl
        val metadata = bookUrl?.let { scraper.fetchBookMetadata(it) }

        val book = Book(
            id = bookId,
            source = BookSource.AKNINGA,
            title = metadata?.title ?: bookData.titleOnly ?: bookData.title ?: "Unknown",
            author = metadata?.author ?: bookData.author ?: "Unknown",
            genre = metadata?.genre,
            description = metadata?.description,
            coverUrl = metadata?.coverUrl ?: bookData.previewUrl,
            rating = metadata?.rating,
            ratingCount = metadata?.ratingCount,
            url = bookUrl,
            // K3 prerequisite (review finding 8): akniga books expose their
            // series identity from the "Серия" block, so the series link on
            // the detail page and cross-provider matching have an identity
            // to work with. The position stays verbatim.
            language = "ru",
            languageNative = "Русский",
            seriesName = metadata?.seriesName,
            seriesId = metadata?.seriesId,
            seriesPosition = metadata?.seriesPosition,
        )

        // 3. Chapters: time offsets in the single audio file
        val chapters = bookData.items.mapIndexed { index, item ->
            Chapter(
                id = "$bookId-ch$index",
                bookId = bookId,
                bookSource = BookSource.AKNINGA,
                position = index + 1,
                title = item.title?.takeIf { it.isNotBlank() } ?: "Chapter ${index + 1}",
                audioUrl = bookData.audioUrl!!,
                durationMs = item.duration?.times(1000),
                startOffsetMs = (item.timeFromStart ?: 0) * 1000,
            )
        }

        // Cache for offline detail viewing (F1.3): write and read back the
        // persisted rows, so user-owned fields and download state survive.
        // Social proof is not Room-persisted: overlay only the fresh values.
        val persisted = bookCache.cache(book, chapters)
        val freshRating = book.rating?.takeIf { it > 0.0 && it <= 5.0 }
        return persisted.copy(
            book = persisted.book.copy(
                rating = freshRating,
                ratingCount = if (freshRating != null) book.ratingCount?.takeIf { it > 0 } else null,
            ),
        )
    }

    override fun getBookmarks(): Flow<List<Book>> =
        bookDao.observeBookmarks().map { entities -> entities.map { it.toDomain() } }

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) {
        // Ensure the row exists (bookmarks can be set on never-cached search
        // results); INSERT OR IGNORE keeps an already-cached book's state.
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

    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage {
        require(source == BookSource.AKNINGA) { "AknigaBookRepository cannot list $source releases" }
        val cacheKey = "${BookSource.AKNINGA.name}:updated:$page"
        val cached = searchCacheDao.getAny(cacheKey)
        if (cached != null && cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
            // F5 review fix 3: the envelope keeps the cached page's flags.
            val envelope = org.readaloud.app.data.local.CachedPageEnvelope.decode(json, cached.resultsJson)
            return SourcePage(
                books = envelope.books,
                fullPage = envelope.fullPage,
                nextCursor = envelope.nextCursor,
                fromCache = true,
            )
        }
        // Review remediation F5.0 + F8.2 support: a failed /updated/ fetch
        // throws (after the session reset) - it is never cached as empty.
        val listing = catching { scraper.getUpdated(page) }.fold(
            onSuccess = { it },
            onFailure = { t ->
                // F5 review fix 13: a cancellation (the federation's timeout
                // included) never wipes the session.
                if (t !is kotlin.coroutines.cancellation.CancellationException) {
                    httpClient.invalidateSession()
                }
                throw t
            },
        )
        val books = listing.results.map { it.toBook() }
        searchCacheDao.upsert(
            SearchCacheEntity(
                key = cacheKey,
                source = BookSource.AKNINGA.name,
                query = "",
                resultsJson = org.readaloud.app.data.local.CachedPageEnvelope.encode(
                    json, books, listing.fullPage,
                    if (listing.fullPage) (page + 1).toString() else null,
                ),
                cachedAt = System.currentTimeMillis(),
            )
        )
        return SourcePage(
            books = books,
            fullPage = listing.fullPage,
            nextCursor = if (listing.fullPage) (page + 1).toString() else null,
        )
    }

    private fun AknigaSearchResult.toBook(): Book = Book(
        id = bookId,
        source = BookSource.AKNINGA,
        title = title,
        author = author,
        genre = genre,
        coverUrl = coverUrl,
        url = url,
    )

    private fun deserialize(resultsJson: String): List<Book> =
        json.decodeFromString(ListSerializer(Book.serializer()), resultsJson)

    private fun cacheKey(query: SearchQuery): String =
        "${query.source.name}:${query.query}:${query.genre ?: "-"}:${query.page}"

    private companion object {
        const val CACHE_TTL_MS = 60L * 60L * 1000L // 1 hour
    }
}
