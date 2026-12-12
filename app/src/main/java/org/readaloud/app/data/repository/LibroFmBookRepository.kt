package org.readaloud.app.data.repository

import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.BookCache
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository

/**
 * The libro.fm delegate (LIBROFM_PROVIDER_DESIGN 9). This registration
 * skeleton exists so the source joins the compile-time safety nets
 * (L1.1/L1.2): search/details throw [LibroFmUnavailableException] until the
 * anonymous surface lands (L1.6 - search with the 24-result page contract,
 * details with the fresh tier + reviews/rank/sample carriers, honest-empty
 * new releases), so an enabled-but-unimplemented source degrades through the
 * existing unavailability ladder instead of crashing.
 *
 * Bookmarks and cached reads are the source-agnostic Room paths (the
 * Yandex/Knigavuhe pattern) - they work as soon as any row exists.
 *
 * The owned tier (auth, library, manifest, whole-book download, copy) is
 * gated on the L0.4 entitlement captures and lands in L2/L3
 * (LIBROFM_IMPLEMENTATION_PLAN).
 */
@Singleton
class LibroFmBookRepository @Inject constructor(
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    @Suppress("unused") private val bookCache: BookCache, // L1.6: cacheMetadataOnly writes
) : BookRepository {

    class LibroFmUnavailableException(message: String) : IOException(message)

    override suspend fun search(query: SearchQuery): SourcePage {
        require(query.source == BookSource.LIBRO_FM) {
            "LibroFmBookRepository cannot search ${query.source}"
        }
        // L1.6: explore/search with the pinned pagination contract
        // (page size 24, 1-based, apiPage = query.page + 1).
        throw LibroFmUnavailableException("libro.fm search arrives with L1.6")
    }

    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage {
        require(source == BookSource.LIBRO_FM) {
            "LibroFmBookRepository cannot list $source releases"
        }
        // Honest empty page (design 8): the curated new-releases playlist id
        // is unpinned until the L0.4 account captures; the shelf collapses
        // gracefully (the Yandex precedent) - never a fabricated list.
        return SourcePage(books = emptyList(), fullPage = false)
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.LIBRO_FM) {
            "LibroFmBookRepository cannot load $source books"
        }
        // L1.6: explore/audiobook_details/{isbn} + the fresh tier
        // (owned/forSale/requiresDrm) + reviews/rank/sampleUrl carriers.
        throw LibroFmUnavailableException("libro.fm details arrive with L1.6")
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
}
