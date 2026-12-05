package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity

@Dao
interface ChapterDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(chapters: List<ChapterEntity>)

    @Query("SELECT * FROM chapters WHERE book_id = :bookId AND book_source = :source ORDER BY position ASC")
    fun observeChapters(bookId: String, source: String): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters WHERE book_id = :bookId AND book_source = :source ORDER BY position ASC")
    suspend fun getChapters(bookId: String, source: String): List<ChapterEntity>

    @Query("SELECT * FROM chapters WHERE id = :chapterId")
    suspend fun getChapter(chapterId: String): ChapterEntity?

    @Query(
        """
        UPDATE chapters
        SET is_downloaded = :downloaded,
            local_path = :localPath,
            downloaded_at = CASE WHEN :downloaded THEN :timestamp ELSE NULL END
        WHERE id = :chapterId
        """
    )
    suspend fun updateDownloadStatus(chapterId: String, downloaded: Boolean, localPath: String?, timestamp: Long)

    @Query(
        """
        UPDATE chapters
        SET audio_url = :audioUrl, url_resolved_at = :resolvedAt
        WHERE id = :chapterId
        """
    )
    suspend fun updateAudioUrl(chapterId: String, audioUrl: String, resolvedAt: Long)

    @Query("SELECT COUNT(*) FROM chapters WHERE book_id = :bookId AND book_source = :source AND is_downloaded = 1")
    suspend fun countDownloaded(bookId: String, source: String): Int

    @Query("DELETE FROM chapters WHERE book_id = :bookId AND book_source = :source")
    suspend fun deleteForBook(bookId: String, source: String)

    @Query("SELECT * FROM chapters WHERE is_downloaded = 1 ORDER BY downloaded_at ASC")
    fun observeAllDownloaded(): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters")
    fun observeAllChapters(): Flow<List<ChapterEntity>>

    @Query(
        """
        SELECT b.* FROM books b
        JOIN chapters c ON c.book_id = b.id AND c.book_source = b.source
        WHERE c.is_downloaded = 1
        GROUP BY b.id, b.source
        ORDER BY MAX(c.downloaded_at) DESC
        """
    )
    fun observeBooksWithDownloads(): Flow<List<BookEntity>>
}