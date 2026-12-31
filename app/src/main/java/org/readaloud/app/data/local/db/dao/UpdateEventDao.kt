// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.UpdateEventEntity

@Dao
interface UpdateEventDao {

    @Query("SELECT * FROM update_events WHERE dismissed = 0 ORDER BY seen ASC, created_at DESC")
    fun observeAll(): Flow<List<UpdateEventEntity>>

    @Query("SELECT COUNT(*) FROM update_events WHERE seen = 0 AND dismissed = 0")
    fun observeUnseenCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM update_events")
    fun observeTotalCount(): Flow<Int>

    @Query("SELECT * FROM update_events WHERE id = :id LIMIT 1")
    suspend fun get(id: String): UpdateEventEntity?

    /** Idempotent recording: an existing event (same id) is left untouched. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(event: UpdateEventEntity): Long

    @Query("UPDATE update_events SET seen = 1 WHERE id = :id")
    suspend fun markSeen(id: String)

    @Query("UPDATE update_events SET seen = 1 WHERE seen = 0")
    suspend fun markAllSeen()

    @Query("UPDATE update_events SET dismissed = 1 WHERE id = :id")
    suspend fun dismiss(id: String)
}