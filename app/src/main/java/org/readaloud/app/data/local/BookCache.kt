// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import androidx.room.withTransaction
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.Chapter

/**
 * The one write path for cached book details (review remediation plan F1.3,
 * findings A3/A20): writes the book and its chapters TOGETHER and returns the
 * persisted details read back inside the same transaction. The returned
 * details therefore reflect what is actually stored - user-owned fields
 * (bookmark, pin, last-played, work key, first-seen) and download state
 * survive, and from F2.1 the rows will carry local paths the player needs.
 *
 * Room cannot span two DAOs with one @Transaction method, so the transaction
 * is opened here (androidx.room.withTransaction) around the two DAO
 * transactions [BookDao.cacheMetadata] and [ChapterDao.cacheChapters]; nested
 * transactions join the outer one.
 */
interface BookCache {

    /**
     * Writes [book] and [chapters] as one unit and returns the persisted
     * details read back inside the write transaction. Never touches files and
     * never deletes downloaded rows; an empty [chapters] leaves existing rows
     * in place.
     */
    suspend fun cache(book: Book, chapters: List<Chapter>): BookDetails

    /**
     * Writes ONLY the book metadata (libro.fm pre-download path, LIBROFM
     * provider design 9): chapter rows are never touched - for this source
     * rows exist only while their local audio exists (design 6), and the
     * generic [cache] would persist audio-less manifest rows. The read-back
     * returns the persisted book with whatever chapter rows are already
     * stored (an empty list when nothing was downloaded).
     */
    suspend fun cacheMetadataOnly(book: Book): BookDetails
}

@Singleton
class RoomBookCache @Inject constructor(
    private val database: ReadAloudDatabase,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
) : BookCache {

    override suspend fun cache(book: Book, chapters: List<Chapter>): BookDetails =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            database.withTransaction {
                val cachedAt = System.currentTimeMillis()
                bookDao.cacheMetadata(book.toEntity().copy(cachedAt = cachedAt))
                chapterDao.cacheChapters(book.id, book.source.name, chapters.map { it.toEntity() })
                val persistedBook = bookDao.getById(book.id, book.source.name)?.toDomain() ?: book
                // Only the rows of the INCOMING listing are visible: stale
                // downloaded rows (Internet Archive file names, ABS inos and
                // shrunk akniga lists all change ids on a re-scan) stay in the
                // database for the F4.6 reconciler, but must not appear in the
                // details as duplicate, dead-URL chapters. Since the F2 review
                // fixes (findings 5/6) the re-cache MARKS kept stale rows
                // (chapters.is_stale), so the filter lives in
                // [ChapterDao.getVisibleChapters] - and the same rule serves
                // the cached read paths and the continue-listing aggregates.
                // An empty incoming list is a no-op: the persisted rows are
                // what is shown.
                val visible = chapterDao.getVisibleChapters(book.id, book.source.name)
                BookDetails(
                    book = persistedBook,
                    chapters = visible.map { it.toDomain() },
                )
            }
        }

    /**
     * Metadata-only write (LIBROFM provider design 9, plan L1.4): the book
     * row inside one transaction, chapter rows deliberately untouched - the
     * row-existence invariant (rows exist only while their local audio does)
     * is the caller's contract; the read-back mirrors [cache]'s (persisted
     * book + visible rows, which is the empty list pre-download).
     */
    override suspend fun cacheMetadataOnly(book: Book): BookDetails =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            database.withTransaction {
                val cachedAt = System.currentTimeMillis()
                bookDao.cacheMetadata(book.toEntity().copy(cachedAt = cachedAt))
                val persistedBook = bookDao.getById(book.id, book.source.name)?.toDomain() ?: book
                val visible = chapterDao.getVisibleChapters(book.id, book.source.name)
                BookDetails(
                    book = persistedBook,
                    chapters = visible.map { it.toDomain() },
                )
            }
        }
}
