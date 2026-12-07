package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity

@Dao
interface ChapterDao {

    /**
     * Persistence integrity (review remediation plan F1.2, finding C1): INSERT
     * OR IGNORE never resets a row's download state; the fields of an existing
     * row are refreshed through [updateChapterFields] only.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(chapter: ChapterEntity)

    /**
     * Refreshes the provider-owned fields of an existing row by id. Download
     * state (is_downloaded, local_path, downloaded_at) is NOT written here:
     * only its targeted setter [updateDownloadStatus] may touch it.
     */
    @Query(
        """
        UPDATE chapters SET
            position = :position,
            title = :title,
            audio_url = :audioUrl,
            duration_ms = :durationMs,
            start_offset_ms = :startOffsetMs,
            url_resolved_at = :urlResolvedAt
        WHERE id = :chapterId
        """,
    )
    suspend fun updateChapterFields(
        chapterId: String,
        position: Int,
        title: String,
        audioUrl: String,
        durationMs: Long?,
        startOffsetMs: Long,
        urlResolvedAt: Long?,
    )

    /**
     * Deletes the book's stale rows, but only rows the user owns nothing on
     * (is_downloaded = 0): a downloaded chapter whose id left the source's
     * listing stays, for the F4.6 reconciler or an explicit user delete.
     */
    @Query(
        """
        DELETE FROM chapters
        WHERE book_id = :bookId AND book_source = :source
            AND is_downloaded = 0 AND id NOT IN (:ids)
        """,
    )
    suspend fun deleteStaleNotDownloaded(bookId: String, source: String, ids: List<String>)

    /**
     * The chapter re-cache entry point (the C1 fix). Insert new rows, refresh
     * the provider-owned fields of existing ones, drop stale rows that carry
     * no download state. An EMPTY list is a no-op: it never means "delete
     * everything" (a failed parse or a temporarily non-playable page must not
     * wipe a book's chapters). Never touches files.
     */
    @Transaction
    suspend fun cacheChapters(bookId: String, source: String, chapters: List<ChapterEntity>) {
        if (chapters.isEmpty()) return
        for (chapter in chapters) {
            insertOrIgnore(chapter)
            updateChapterFields(
                chapterId = chapter.id,
                position = chapter.position,
                title = chapter.title,
                audioUrl = chapter.audioUrl,
                durationMs = chapter.durationMs,
                startOffsetMs = chapter.startOffsetMs,
                urlResolvedAt = chapter.urlResolvedAt,
            )
        }
        // Chunked: each id binds one host variable and platform SQLite caps
        // those at 999 per statement (SQLITE_MAX_VARIABLE_NUMBER).
        chapters.map { it.id }.chunked(SQL_VARIABLE_CHUNK).forEach { ids ->
            deleteStaleNotDownloaded(bookId, source, ids)
        }
    }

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

    private companion object {
        /** Stays well under the platform's 999 host variables per statement. */
        const val SQL_VARIABLE_CHUNK = 500
    }
}
