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
                bookDao.cacheMetadata(book.toEntity())
                chapterDao.cacheChapters(book.id, book.source.name, chapters.map { it.toEntity() })
                BookDetails(
                    book = bookDao.getById(book.id, book.source.name)?.toDomain() ?: book,
                    chapters = chapterDao.getChapters(book.id, book.source.name).map { it.toDomain() },
                )
            }
        }
}
