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
     * Refreshes the provider-owned fields of an existing row, scoped to the
     * book (id alone is not enough: ids can repeat across books). Download
     * state (is_downloaded, local_path, downloaded_at) is NOT written here:
     * only its targeted setter [updateDownloadStatus] may touch it. An absent
     * url_resolved_at is kept: a re-cache carrying no resolution stamp must
     * not erase the stored one.
     */
    @Query(
        """
        UPDATE chapters SET
            position = :position,
            title = :title,
            audio_url = :audioUrl,
            duration_ms = :durationMs,
            start_offset_ms = :startOffsetMs,
            url_resolved_at = COALESCE(:urlResolvedAt, url_resolved_at),
            is_stale = 0
        WHERE id = :chapterId AND book_id = :bookId AND book_source = :source
        """,
    )
    suspend fun updateChapterFields(
        bookId: String,
        source: String,
        chapterId: String,
        position: Int,
        title: String,
        audioUrl: String,
        durationMs: Long?,
        startOffsetMs: Long,
        urlResolvedAt: Long?,
    )

    /**
     * Marks the named kept-stale rows (F2 review findings 5/6): their ids left
     * the source's listing but they stay for the F4.6 reconciler because they
     * are downloaded. The visible-chapters read path and the continue-listing
     * JOIN aggregates exclude them exactly. The caller chunks the `IN` to stay
     * under the platform's host variable limit.
     */
    @Query(
        """
        UPDATE chapters SET is_stale = 1
        WHERE book_id = :bookId AND book_source = :source AND id IN (:ids)
        """,
    )
    suspend fun markStale(bookId: String, source: String, ids: List<String>)

    /**
     * Deletes the named stale rows of the book, but only rows the user owns
     * nothing on (is_downloaded = 0): a downloaded chapter whose id left the
     * source's listing stays, for the F4.6 reconciler or an explicit user
     * delete. The CALLER computes the stale set in Kotlin; the positive
     * `IN` here is chunked by the caller to stay under the platform's host
     * variable limit - a NOT IN over chunks would wipe the other chunks' rows.
     */
    @Query(
        """
        DELETE FROM chapters
        WHERE book_id = :bookId AND book_source = :source
            AND is_downloaded = 0 AND id IN (:ids)
        """,
    )
    suspend fun deleteStaleNotDownloaded(bookId: String, source: String, ids: List<String>)

    /**
     * The chapter re-cache entry point (the C1 fix). Insert new rows, refresh
     * the provider-owned fields of existing ones, drop stale rows that carry
     * no download state. An EMPTY list is a no-op: it never means "delete
     * everything" (a failed parse or a temporarily non-playable page must not
     * wipe a book's chapters). Never touches files.
     *
     * The stale set is computed in Kotlin from the persisted rows (persisted
     * ids minus incoming ids): chunked NOT IN deletes would destroy the rows
     * of the other chunks on any book with more chapters than the chunk size.
     */
    @Transaction
    suspend fun cacheChapters(bookId: String, source: String, chapters: List<ChapterEntity>) {
        if (chapters.isEmpty()) return
        for (chapter in chapters) {
            insertOrIgnore(chapter)
            updateChapterFields(
                bookId = bookId,
                source = source,
                chapterId = chapter.id,
                position = chapter.position,
                title = chapter.title,
                audioUrl = chapter.audioUrl,
                durationMs = chapter.durationMs,
                startOffsetMs = chapter.startOffsetMs,
                urlResolvedAt = chapter.urlResolvedAt,
            )
        }
        val incoming = chapters.mapTo(mutableSetOf()) { it.id }
        val stale = getChapters(bookId, source).filter { it.id !in incoming }
        stale.chunked(SQL_VARIABLE_CHUNK).forEach { chunk ->
            deleteStaleNotDownloaded(bookId, source, chunk.map { it.id })
        }
        // The stale rows that survive (downloaded: the F4.6 reconciler or an
        // explicit user delete owns them) are MARKED, so the visible-chapters
        // read path and the continue-listing JOIN aggregates can exclude them
        // exactly (F2 review findings 5/6) without guessing freshness.
        val keptStale = stale.filter { it.isDownloaded }.map { it.id }
        keptStale.chunked(SQL_VARIABLE_CHUNK).forEach { chunk ->
            markStale(bookId, source, chunk)
        }
    }

    @Query("SELECT * FROM chapters WHERE book_id = :bookId AND book_source = :source ORDER BY position ASC")
    fun observeChapters(bookId: String, source: String): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters WHERE book_id = :bookId AND book_source = :source ORDER BY position ASC")
    suspend fun getChapters(bookId: String, source: String): List<ChapterEntity>

    /**
     * The rows the BookCache read-back returns: the CURRENT listing's rows
     * only. Stale kept-downloaded rows are excluded here, so cached details
     * and the offline queue can never carry a duplicate or dead chapter (F2
     * review findings 5/6). Download/worker paths use [getChapters]: they
     * must still see the stale rows' files.
     */
    @Query(
        """
        SELECT * FROM chapters
        WHERE book_id = :bookId AND book_source = :source AND is_stale = 0
        ORDER BY position ASC
        """,
    )
    suspend fun getVisibleChapters(bookId: String, source: String): List<ChapterEntity>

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

    /**
     * Clears the download state of every chapter row of the book while KEEPING
     * the rows: the cached titles/positions/URLs back Continue Listening
     * progress and offline detail views after a download deletion.
     */
    @Query(
        """
        UPDATE chapters
        SET is_downloaded = 0, local_path = NULL, downloaded_at = NULL
        WHERE book_id = :bookId AND book_source = :source
        """,
    )
    suspend fun clearDownloadState(bookId: String, source: String)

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
