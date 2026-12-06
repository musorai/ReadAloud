package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.FollowEntity

@Dao
interface FollowDao {

    @Query("SELECT * FROM follows ORDER BY followed_at DESC")
    fun observeAll(): Flow<List<FollowEntity>>

    @Query("SELECT * FROM follows WHERE type = :type ORDER BY followed_at DESC")
    fun observeByType(type: String): Flow<List<FollowEntity>>

    @Query("SELECT * FROM follows WHERE type = :type AND source = :source AND external_id = :externalId LIMIT 1")
    suspend fun get(type: String, source: String, externalId: String): FollowEntity?

    @Upsert
    suspend fun upsert(follow: FollowEntity)

    @Query("DELETE FROM follows WHERE type = :type AND source = :source AND external_id = :externalId")
    suspend fun delete(type: String, source: String, externalId: String)
}