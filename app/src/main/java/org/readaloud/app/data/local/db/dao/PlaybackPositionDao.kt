package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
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
}