package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.ServerCopyEntity

@Dao
interface ServerCopyDao {
    @Query("SELECT * FROM server_copies ORDER BY copied_at DESC")
    fun observeAll(): Flow<List<ServerCopyEntity>>

    @Query("SELECT * FROM server_copies WHERE book_key = :bookKey")
    suspend fun get(bookKey: String): ServerCopyEntity?

    @Upsert
    suspend fun upsert(copy: ServerCopyEntity)

    @Query("DELETE FROM server_copies WHERE book_key = :bookKey")
    suspend fun delete(bookKey: String)
}