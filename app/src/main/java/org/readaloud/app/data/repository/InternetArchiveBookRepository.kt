package org.readaloud.app.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.data.remote.internetarchive.InternetArchiveQuery
import org.readaloud.app.data.remote.internetarchive.toBook
import org.readaloud.app.data.remote.internetarchive.toBookDetails
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Eligibility
import org.readaloud.app.domain.model.EligibilityManifest
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.SettingsRepository

class InternetArchiveBookNotfoundException(bookId: String) : Exception("Internet Archive item not found: $bookId")

/**
 * Internet Archive as a [BookSource]: the multilingual backbone. Search/browse are
 * restricted to the manifest-approved collections (currently librivoxaudio), so the
 * source is a curated catalogue, not an unrestricted Archive browser. Language
 * filtering is server-side using IA's ISO 639-2 index; the user's preferred
 * language tags are converted to 639-2 for the query (DESIGN.md "Language settings").
 *
 * If the eligibility manifest cannot be read or approves nothing, search returns
 * empty rather than falling back to unapproved content: unknown rights never imply
 * permission.
 */
@Singleton
class InternetArchiveBookRepository @Inject constructor(
    private val api: InternetArchiveApi,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val networkMonitor: org.readaloud.app.data.remote.NetworkMonitor,
    private val settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
    private val json: Json,
) : BookRepository {

    private val manifest: EligibilityManifest by lazy { loadManifest() }

    private val approvedCollections: List<String> by lazy {
        Eligibility.playableCollections(manifest, BookSource.INTERNET_ARCHIVE).map { it.id }
    }

    private fun loadManifest(): EligibilityManifest = runCatching {
        context.assets.open(MANIFEST_ASSET).bufferedReader().use { stream ->
            json.decodeFromString(EligibilityManifest.serializer(), stream.readText())
        }
    }.getOrDefault(EligibilityManifest())

    override suspend fun search(query: SearchQuery): List<Book> {
        require(query.source == BookSource.INTERNET_ARCHIVE) {
            "InternetArchiveBookRepository cannot search ${query.source}"
        }
        val collections = approvedCollections
        if (collections.isEmpty() || !networkMonitor.isCurrentlyOnline()) return emptyList()
        val q = InternetArchiveQuery.build(
            collections,
            query.query.trim(),
            settingsRepository.settings.first().preferredLanguages,
        )
        val response = api.advancedSearch(
            query = q,
            fields = SEARCH_FIELDS,
            rows = query.pageSize,
            page = query.page + 1, // IA advancedsearch is 1-based
            sort = if (query.query.isBlank()) listOf("publicdate desc") else emptyList(),
        )
        return response.response.docs.map { it.toBook() }
    }

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        require(source == BookSource.INTERNET_ARCHIVE) { "InternetArchiveBookRepository cannot load $source" }
        if (networkMonitor.isCurrentlyOnline()) {
            try {
                val details = api.metadata(bookId).toBookDetails()
                bookDao.upsert(details.book.toEntity().copy(cachedAt = System.currentTimeMillis()))
                chapterDao.upsertAll(details.chapters.map { it.toEntity() })
                return details
            } catch (e: IOException) {
                // fall through to cache
            }
        }
        val cachedBook = bookDao.getById(bookId, source.name)?.toDomain()
            ?: throw InternetArchiveBookNotfoundException(bookId)
        val cachedChapters = chapterDao.getChapters(bookId, source.name).map { it.toDomain() }
        return BookDetails(book = cachedBook, chapters = cachedChapters)
    }

    override suspend fun getNewReleases(source: BookSource, page: Int): List<Book> {
        require(source == BookSource.INTERNET_ARCHIVE) { "InternetArchiveBookRepository cannot list $source releases" }
        val collections = approvedCollections
        if (collections.isEmpty() || !networkMonitor.isCurrentlyOnline()) return emptyList()
        val q = InternetArchiveQuery.build(
            collections,
            null,
            settingsRepository.settings.first().preferredLanguages,
        )
        val response = api.advancedSearch(
            query = q,
            fields = SEARCH_FIELDS,
            rows = PAGE_SIZE,
            page = page + 1,
            sort = listOf("publicdate desc"),
        )
        return response.response.docs.map { it.toBook() }
    }

    // --- Bookmarks and cache live in the shared Room tables (source-agnostic). ---

    override fun getBookmarks(): Flow<List<Book>> =
        bookDao.observeBookmarks().map { entities -> entities.map { it.toDomain() } }

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) {
        bookDao.upsert(book.toEntity())
        bookDao.setBookmarked(book.id, book.source.name, bookmarked)
    }

    override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
        bookDao.getById(bookId, source.name)?.toDomain()

    override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? {
        val book = bookDao.getById(bookId, source.name)?.toDomain() ?: return null
        val chapters = chapterDao.getChapters(bookId, source.name).map { it.toDomain() }
        return BookDetails(book = book, chapters = chapters)
    }

    private companion object {
        const val MANIFEST_ASSET = "eligibility-manifest.json"
        const val PAGE_SIZE = 20
        val SEARCH_FIELDS = listOf("identifier", "title", "creator", "language", "year")
    }
}