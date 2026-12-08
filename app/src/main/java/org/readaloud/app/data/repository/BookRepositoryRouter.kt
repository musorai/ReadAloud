package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Routes [BookRepository] calls to the per-source implementation. Bookmarks and
 * cached books live in shared Room tables, so those are source-agnostic and served
 * by either delegate. `search`/`getNewReleases` pass the per-source
 * [SourcePage] through unchanged (review remediation F5.0).
 */
@Singleton
class BookRepositoryRouter @Inject constructor(
    private val librivox: LibriVoxBookRepository,
    private val akniga: AknigaBookRepository,
    private val audiobookshelf: org.readaloud.app.data.remote.abs.AbsBookRepository,
    private val internetArchive: InternetArchiveBookRepository,
    private val knigavuhe: KnigavuheBookRepository,
) : BookRepository {

    private fun repo(source: BookSource): BookRepository = when (source) {
        BookSource.LIBRIVOX -> librivox
        BookSource.AKNINGA -> akniga
        BookSource.ABS_SERVER -> audiobookshelf
        BookSource.INTERNET_ARCHIVE -> internetArchive
        BookSource.KNIGAVUHE -> knigavuhe
    }

    override suspend fun search(query: SearchQuery): SourcePage = repo(query.source).search(query)

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails =
        repo(source).getBookDetails(bookId, source)

    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage =
        repo(source).getNewReleases(source, page, languageOverride)

    override fun getBookmarks(): Flow<List<Book>> = librivox.getBookmarks()

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) =
        librivox.setBookmarked(book, bookmarked)

    override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
        librivox.getCachedBook(bookId, source)

    override suspend fun getCachedDetails(bookId: String, source: BookSource) =
        librivox.getCachedDetails(bookId, source)
}