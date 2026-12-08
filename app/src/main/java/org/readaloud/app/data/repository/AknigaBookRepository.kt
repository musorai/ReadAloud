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
 * When the token flow or decryption fails, [getBookDetails] still returns metadata
 * and chapters WITHOUT audio URLs is not an option - instead it throws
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

    override suspend fun search(query: SearchQuery): List<Book> {
        require(query.source == BookSource.AKNINGA) {
            "AknigaBookRepository cannot search ${query.source}"
        }

        val cacheKey = cacheKey(query)
        val cached = searchCacheDao.getAny(cacheKey)
        if (cached != null && cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
            return deserialize(cached.resultsJson)
        }

        val results = if (query.genre != null) {
            // For akniga, genre carries the section slug (e.g. "fantasy")
            scraper.getSection(query.genre, query.page)
        } else if (query.query.isBlank()) {
            scraper.getUpdated()
        } else {
            scraper.search(query.query, query.page)
        }

        val books = results.map { it.toBook() }
        searchCacheDao.upsert(
            SearchCacheEntity(
                key = cacheKey,
                source = query.source.name,
                query = query.query,
                resultsJson = json.encodeToString(ListSerializer(Book.serializer()), books),
                cachedAt = System.currentTimeMillis(),
            )
        )
        return books
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.AKNINGA) { "AknigaBookRepository cannot load $source books" }

        val cachedBook = bookDao.getById(bookId, source.name)
        val bookUrl = cachedBook?.sourceUrl

        // 1. Token flow: chapters + audio URL. Referer: book page when known, else homepage.
        val referer = bookUrl ?: AknigaHttpClient.BASE_URL
        val bookData: AknigaBookData = try {
            httpClient.getBookData(bookId, referer)
        } catch (e: AknigaHttpClient.AknigaException) {
            httpClient.invalidateSession()
            throw AknigaUnavailableException("akniga.org is unavailable: ${e.message}")
        }

        if (bookData.audioUrl == null) {
            throw AknigaUnavailableException("Could not decrypt audio URL (site may have rotated keys)")
        }

        // 2. Metadata: JSON-LD when we have the book URL, else book data fields
        val metadata = bookUrl?.let { scraper.fetchBookMetadata(it) }

        val book = Book(
            id = bookId,
            source = BookSource.AKNINGA,
            title = metadata?.title ?: bookData.titleOnly ?: bookData.title ?: "Unknown",
            author = metadata?.author ?: bookData.author ?: "Unknown",
            genre = metadata?.genre,
            description = metadata?.description,
            coverUrl = metadata?.coverUrl ?: bookData.previewUrl,
            url = bookUrl ?: bookData.bookUrl,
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
        return bookCache.cache(book, chapters)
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

    override suspend fun getNewReleases(source: BookSource, page: Int): List<Book> {
        require(source == BookSource.AKNINGA) { "AknigaBookRepository cannot list $source releases" }
        val cacheKey = "${BookSource.AKNINGA.name}:updated:$page"
        val cached = searchCacheDao.getAny(cacheKey)
        if (cached != null && cached.cachedAt >= System.currentTimeMillis() - CACHE_TTL_MS) {
            return deserialize(cached.resultsJson)
        }
        val results = catching { scraper.getUpdated(page) }.getOrDefault(emptyList())
        val books = results.map { it.toBook() }
        searchCacheDao.upsert(
            SearchCacheEntity(
                key = cacheKey,
                source = BookSource.AKNINGA.name,
                query = "",
                resultsJson = json.encodeToString(ListSerializer(Book.serializer()), books),
                cachedAt = System.currentTimeMillis(),
            )
        )
        return books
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