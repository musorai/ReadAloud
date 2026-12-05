package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SearchQuery

interface BookRepository {
    /** Search a source. Implementations serve cached results within TTL and when offline. */
    suspend fun search(query: SearchQuery): List<Book>

    /** Full details including chapters. Caches to Room on success. */
    suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails

    /** Browse content for the idle search state: newest releases first, per source. */
    suspend fun getNewReleases(source: BookSource, limit: Int = 20): List<Book>

    fun getBookmarks(): Flow<List<Book>>

    suspend fun setBookmarked(book: Book, bookmarked: Boolean)

    /** Locally cached book row, if any. Used for offline library browsing. */
    suspend fun getCachedBook(bookId: String, source: BookSource): Book?
}