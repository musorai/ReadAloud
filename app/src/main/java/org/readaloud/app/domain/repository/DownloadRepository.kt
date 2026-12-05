package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CacheStats
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.DownloadedBook

interface DownloadRepository {
    /** Enqueue the per-chapter download chain for a book (Task 4.1). */
    suspend fun downloadBook(bookId: String, source: BookSource, chapters: List<Chapter>)

    /** Enqueue a single chapter download. */
    suspend fun downloadChapter(chapter: Chapter)

    fun getDownloadedBooks(): Flow<List<DownloadedBook>>

    /** Cancel all in-flight work for a book. */
    suspend fun cancelBook(bookId: String)

    /** Delete files and DB rows for a book. */
    suspend fun deleteDownload(bookId: String, source: BookSource)

    suspend fun setPinned(bookId: String, source: BookSource, pinned: Boolean)

    /** Evict oldest non-pinned downloads beyond the configured limit. */
    suspend fun enforceCacheLimit()

    fun getCacheStats(): Flow<CacheStats>
}