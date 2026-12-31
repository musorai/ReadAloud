// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity

@Dao
interface PlaybackPositionDao {

    @Query("SELECT * FROM playback_positions WHERE book_id = :bookId AND book_source = :source")
    suspend fun get(bookId: String, source: String): PlaybackPositionEntity?

    /** Live single-book position (review remediation plan F2.6): the detail page's Resume reflects the latest position. */
    @Query("SELECT * FROM playback_positions WHERE book_id = :bookId AND book_source = :source")
    fun observe(bookId: String, source: String): kotlinx.coroutines.flow.Flow<PlaybackPositionEntity?>

    @Query("SELECT * FROM playback_positions ORDER BY updated_at DESC LIMIT 1")
    suspend fun getMostRecent(): PlaybackPositionEntity?

    @Query("SELECT * FROM playback_positions")
    fun observeAll(): kotlinx.coroutines.flow.Flow<List<PlaybackPositionEntity>>

    @Query("DELETE FROM playback_positions WHERE book_id = :bookId AND book_source = :source")
    suspend fun deletePortable(bookId: String, source: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(position: PlaybackPositionEntity)

    @Query("DELETE FROM playback_positions WHERE book_id = :bookId AND book_source = :source")
    suspend fun delete(bookId: String, source: String)

    // --- Continue-listing removal (design 4.1) ---

    /**
     * Targeted position-field update: never reads or writes removed_at, so a
     * periodic save can never erase the removal mark (the review blocker).
     * Returns the number of rows changed (0 = the book was never played).
     */
    @Query(
        "UPDATE playback_positions SET chapter_id = :chapterId, position_ms = :positionMs, " +
            "updated_at = :updatedAt WHERE book_id = :bookId AND book_source = :source",
    )
    suspend fun updatePositionFields(
        bookId: String,
        source: String,
        chapterId: String,
        positionMs: Long,
        updatedAt: Long,
    ): Int

    /**
     * Full-row insert that ignores an existing row. INSERT OR IGNORE is valid
     * on the minSdk-29 platform (SQLite 3.22); the newer ON CONFLICT DO
     * UPDATE syntax is NOT (SQLite 3.24+) - do not "upgrade" this to an
     * upsert: test devices on API 30+ would hide the API 29 failure.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(position: PlaybackPositionEntity)

    /**
     * The preservation save (design 4.1): update the position fields; only a
     * never-played book takes the insert branch (removed_at NULL = active).
     * Transactional so a concurrent removal/deletion cannot interleave.
     */
    @Transaction
    suspend fun savePreservingRemoval(position: PlaybackPositionEntity) {
        val updated = updatePositionFields(
            bookId = position.bookId,
            source = position.bookSource,
            chapterId = position.chapterId,
            positionMs = position.positionMs,
            updatedAt = position.updatedAt,
        )
        if (updated == 0) {
            insertOrIgnore(position)
        }
    }

    @Query(
        "UPDATE playback_positions SET removed_at = :removedAt " +
            "WHERE book_id = :bookId AND book_source = :source",
    )
    suspend fun markRemoved(bookId: String, source: String, removedAt: Long)

    @Query("UPDATE playback_positions SET removed_at = NULL WHERE book_id = :bookId AND book_source = :source")
    suspend fun restore(bookId: String, source: String)

    @Query("SELECT * FROM playback_positions WHERE removed_at IS NOT NULL ORDER BY removed_at DESC")
    fun observeTrashed(): kotlinx.coroutines.flow.Flow<List<PlaybackPositionEntity>>

    @Query("SELECT * FROM playback_positions WHERE removed_at IS NULL ORDER BY updated_at DESC LIMIT 1")
    suspend fun getMostRecentActive(): PlaybackPositionEntity?

    /**
     * The ONE continue-listing JOIN (review remediation plan F2.8, M18):
     * positions, books and the chapter aggregates in a single query. It backs
     * BOTH the continue list and the trash list - the repository maps one
     * implementation of progress/finished out of these rows. Books join as
     * INNER: a position whose book row is missing drops out (the same shape
     * the previous repository-level join produced for a cleared cache).
     * Chapter order is the update time; the trash re-sorts by removal time in
     * memory (lists are small), so the two surfaces share one query.
     */
    @Query(
        """
        SELECT
            p.book_id, p.book_source, p.chapter_id, p.position_ms, p.updated_at, p.removed_at,
            b.id AS b_id, b.source AS b_source, b.title AS b_title, b.author AS b_author,
            b.genre AS b_genre, b.description AS b_description, b.cover_url AS b_cover_url,
            b.duration_ms AS b_duration_ms, b.source_url AS b_source_url,
            b.is_bookmarked AS b_is_bookmarked, b.is_pinned AS b_is_pinned,
            b.last_played_at AS b_last_played_at, b.cached_at AS b_cached_at,
            b.language AS b_language, b.language_native AS b_language_native,
            b.narrator AS b_narrator, b.narration_type AS b_narration_type,
            b.genres AS b_genres, b.series_name AS b_series_name,
            b.series_id AS b_series_id, b.series_position AS b_series_position,
            b.published_year AS b_published_year, b.release_date AS b_release_date,
            b.added_at AS b_added_at, b.first_seen_at AS b_first_seen_at,
            b.work_key AS b_work_key,
            (SELECT COUNT(*) FROM chapters c
                WHERE c.book_id = p.book_id AND c.book_source = p.book_source AND c.is_stale = 0) AS chapter_count,
            cur.position AS cur_position,
            cur.duration_ms AS cur_duration_ms,
            (SELECT CASE WHEN MIN(COALESCE(c.duration_ms, 0)) > 0 THEN SUM(c.duration_ms) END
                FROM chapters c WHERE c.book_id = p.book_id AND c.book_source = p.book_source
                    AND c.is_stale = 0 AND c.position >= cur.position AND cur.is_stale = 0) AS from_current_ms,
            (SELECT MAX(c.position) FROM chapters c
                WHERE c.book_id = p.book_id AND c.book_source = p.book_source AND c.is_stale = 0) AS last_position,
            (SELECT SUM(c.duration_ms) FROM chapters c
                WHERE c.book_id = p.book_id AND c.book_source = p.book_source AND c.is_stale = 0) AS total_duration_ms,
            (SELECT SUM(c.duration_ms) FROM chapters c
                WHERE c.book_id = p.book_id AND c.book_source = p.book_source AND c.is_stale = 0
                    AND c.position < cur.position) AS before_duration_ms
        FROM playback_positions p
        JOIN books b ON b.id = p.book_id AND b.source = p.book_source
        LEFT JOIN chapters cur ON cur.id = p.chapter_id
            AND cur.book_id = p.book_id AND cur.book_source = p.book_source
        ORDER BY p.updated_at DESC
        """,
    )
    fun observeContinueRows(): kotlinx.coroutines.flow.Flow<List<ContinueRow>>
}

/**
 * One row of [PlaybackPositionDao.observeContinueRows]: the position, its
 * book and the chapter aggregates the shared progress/finished computation
 * needs (review remediation plan F2.8, M18).
 */
data class ContinueRow(
    @androidx.room.Embedded val position: PlaybackPositionEntity,
    @androidx.room.Embedded(prefix = "b_") val book: BookEntity,
    @androidx.room.ColumnInfo(name = "chapter_count") val chapterCount: Int,
    /** 1-based order of the saved chapter within the book; null when the chapter row is gone. */
    @androidx.room.ColumnInfo(name = "cur_position") val currentChapterPosition: Int?,
    @androidx.room.ColumnInfo(name = "cur_duration_ms") val currentChapterDurationMs: Long?,
    /**
     * The 1-based position of the LAST chapter - MAX over the VISIBLE rows
     * (is_stale = 0), not the row count: the re-cache keeps stale downloaded
     * rows whose ids left the listing, and they would overshoot both the
     * count and the max (F2 review findings 5/6).
     */
    @androidx.room.ColumnInfo(name = "last_position") val lastChapterPosition: Int?,
    @androidx.room.ColumnInfo(name = "from_current_ms") val fromCurrentMs: Long?,
    @androidx.room.ColumnInfo(name = "total_duration_ms") val totalDurationMs: Long?,
    @androidx.room.ColumnInfo(name = "before_duration_ms") val beforeDurationMs: Long?,
)