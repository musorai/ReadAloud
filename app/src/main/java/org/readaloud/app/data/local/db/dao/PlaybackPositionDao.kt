package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity

@Dao
interface PlaybackPositionDao {

    @Query("SELECT * FROM playback_positions WHERE book_id = :bookId AND book_source = :source")
    suspend fun get(bookId: String, source: String): PlaybackPositionEntity?

    @Query("SELECT * FROM playback_positions ORDER BY updated_at DESC LIMIT 1")
    suspend fun getMostRecent(): PlaybackPositionEntity?

    @Query("SELECT * FROM playback_positions")
    fun observeAll(): kotlinx.coroutines.flow.Flow<List<PlaybackPositionEntity>>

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
}