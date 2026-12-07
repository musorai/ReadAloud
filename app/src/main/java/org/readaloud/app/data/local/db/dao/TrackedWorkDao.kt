package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.TrackedWorkEntity

@Dao
interface TrackedWorkDao {

    @Query("SELECT * FROM tracked_works ORDER BY tracked_at DESC")
    fun observeAll(): Flow<List<TrackedWorkEntity>>

    @Query("SELECT * FROM tracked_works WHERE work_key = :workKey LIMIT 1")
    suspend fun get(workKey: String): TrackedWorkEntity?

    @Upsert
    suspend fun upsert(work: TrackedWorkEntity)

    @Query("DELETE FROM tracked_works WHERE work_key = :workKey")
    suspend fun delete(workKey: String)

    @Query("UPDATE tracked_works SET last_checked_at = :checkedAt WHERE work_key = :workKey")
    suspend fun recordCheck(workKey: String, checkedAt: Long)
}