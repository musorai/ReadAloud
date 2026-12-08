package org.readaloud.app.data.remote.abs

import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.local.BookCache
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.util.catching

/**
 * Audiobookshelf as a [BookSource]: browse/search/details come from the user's
 * server; audio URLs point at /api/items/{id}/file/{ino}, which the player and
 * downloader fetch with the Bearer header. Bookmarks and cached books live in
 * the shared Room tables, so this repository serves them like the other sources.
 */
@Singleton
class AbsBookRepository @Inject constructor(
    private val client: AbsClient,
    private val connectionManager: AbsConnectionManager,
    private val settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val bookCache: BookCache,
    private val seriesRepository: org.readaloud.app.domain.repository.SeriesRepository,
) : BookRepository {

    override suspend fun search(query: SearchQuery): SourcePage {
        val id = effectiveLibraryId()
        // Browse (blank query) uses the items envelope {results:[...]}; a text query
        // uses the search envelope {book:[{libraryItem}],...}. The two shapes differ,
        // which is why the old single-path parse returned zero results for queries
        // (v0.0.13 defect fix).
        return if (query.query.isBlank()) {
            // Browse sort is server-side for this source (the client-side
            // sortedBrowse is bypassed for it in SearchViewModel).
            val (sort, desc) = when (settingsRepository.settings.first().browseSort) {
                org.readaloud.app.domain.model.BrowseSort.NEWEST -> "addedAt" to true
                org.readaloud.app.domain.model.BrowseSort.TITLE -> "media.metadata.title" to false
                org.readaloud.app.domain.model.BrowseSort.AUTHOR -> "media.metadata.authorName" to false
            }
            val response = client.items(id, page = query.page, limit = query.pageSize, sort = sort, sortDesc = desc)
            val books = response.results.map { toBook(it) }
            // fullPage from the server's own total (review remediation F5.0),
            // never from the filtered list size.
            val fullPage = response.total > query.page * query.pageSize + books.size
            SourcePage(
                books = books,
                fullPage = fullPage,
                nextCursor = if (fullPage) (query.page + 1).toString() else null,
            )
        } else {
            // The server's search endpoint is unpaginated: one full page, no
            // continuation.
            SourcePage(
                books = client.search(id, query.query).book.map { toBook(it.libraryItem) },
            )
        }
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        try {
            val item = client.item(bookId)
            val details = BookDetails(book = toBook(item), chapters = toChapters(item))
            // Cache and return the persisted rows (F1.3): user-owned fields and
            // download state survive the re-cache.
            val persisted = bookCache.cache(details.book, details.chapters)
            recordSeriesMembership(item)
            return persisted
        } catch (e: IOException) {
            // Offline fallback: cached book + chapters (downloaded files)
        }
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
        val response = client.items(
            effectiveLibraryId(), page = page, limit = PAGE_SIZE, sort = "addedAt", sortDesc = true,
        )
        val books = response.results.map { toBook(it) }
        // fullPage from the server's own total (review remediation F5.0).
        val fullPage = response.total > page * PAGE_SIZE + books.size
        return SourcePage(
            books = books,
            fullPage = fullPage,
            nextCursor = if (fullPage) (page + 1).toString() else null,
        )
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
        val chapters = chapterDao.getChapters(bookId, source.name).map { it.toDomain() }
        return BookDetails(book = book, chapters = chapters)
    }

    private suspend fun effectiveLibraryId(): String {
        val state = connectionManager.state.value
        val fromState = state.libraries.firstOrNull { it.id.isNotBlank() }?.id
        if (fromState != null) return fromState
        val stored = settingsRepository.settings.first().absLibraryId
        if (stored.isNotBlank()) return stored
        // First call after a cold start can race the connection manager's
        // library refresh; load once more before giving up on an empty id.
        connectionManager.refreshLibraries()
        return connectionManager.state.value.libraries.firstOrNull { it.id.isNotBlank() }?.id
            ?: settingsRepository.settings.first().absLibraryId
    }

    private suspend fun toBook(item: AbsItem): Book {
        val meta = item.media?.metadata ?: item.mediaMetadata
        // ABS carries the raw language code (e.g. "eng"); normalise to the tag
        // and keep the native value for server-side filter round-trips.
        val language = meta?.language?.let { org.readaloud.app.domain.model.LanguageTags.normalize(it) }
        val series = meta?.series?.firstOrNull()
        return Book(
            id = item.id,
            source = BookSource.ABS_SERVER,
            title = meta?.title ?: item.id,
            author = meta?.authorName ?: "",
            genre = meta?.genres?.firstOrNull(),
            description = meta?.subtitle,
            coverUrl = client.coverUrl(item.id),
            durationMs = null,
            language = language?.tag,
            languageNative = language?.native,
            narrator = meta?.narrators?.firstOrNull(),
            genres = meta?.genres.orEmpty(),
            seriesName = series?.name ?: meta?.seriesName,
            seriesId = series?.id,
            // sequence stays verbatim: fractional or empty values are valid.
            seriesPosition = series?.sequence,
            publishedYear = meta?.publishedYear?.toIntOrNull(),
            addedAt = item.addedAt,
        )
    }

    /**
     * Phase 13 (plan Task 13.1): when the provider exposes series metadata,
     * derive local tracking from it. Membership rows are per (series, book);
     * the series page refines ordering with the server's own CAST(sequence)
     * list when the user opens it. A recording failure here never fails the
     * detail load: tracking is best-effort derived data.
     */
    private suspend fun recordSeriesMembership(item: AbsItem) {
        val meta = item.media?.metadata ?: item.mediaMetadata ?: return
        val links = meta.series.orEmpty()
        if (links.isEmpty()) return
        catching {
            links.forEach { link ->
                if (link.id.isNullOrBlank() || link.name.isNullOrBlank()) return@forEach
                val tracked = AbsSeriesMapper.trackedSeries(
                    AbsSeriesOld(id = link.id, name = link.name),
                )
                seriesRepository.upsertSeries(tracked)
                seriesRepository.upsertBook(
                    org.readaloud.app.domain.model.SeriesBookEntry(
                        seriesId = tracked.id,
                        bookId = item.id,
                        bookSource = BookSource.ABS_SERVER,
                        position = link.sequence,
                        orderIndex = 0,
                    ),
                )
            }
        }
    }

    private suspend fun toChapters(item: AbsItem): List<Chapter> {
        val tracks = item.media?.tracks.orEmpty()
        if (tracks.isEmpty()) {
            return listOf(
                Chapter(
                    id = "${item.id}-0",
                    bookId = item.id,
                    bookSource = BookSource.ABS_SERVER,
                    position = 1,
                    title = item.media?.metadata?.title ?: item.id,
                    audioUrl = client.fileUrl(item.id, 0),
                ),
            )
        }
        return tracks.mapIndexed { index, track ->
            Chapter(
                id = "${item.id}-${track.ino}",
                bookId = item.id,
                bookSource = BookSource.ABS_SERVER,
                position = index + 1,
                title = track.metadata?.title
                    ?: track.audioFile?.metadata?.filename?.substringBeforeLast('.')
                    ?: "Chapter ${index + 1}",
                audioUrl = client.fileUrl(item.id, track.ino),
            )
        }
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}

class BookNotfoundException(bookId: String) : Exception("Book not found: $bookId")