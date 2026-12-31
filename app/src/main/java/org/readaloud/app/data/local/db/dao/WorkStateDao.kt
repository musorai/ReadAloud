// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.WorkStateEntity

@Dao
interface WorkStateDao {

    @Query("SELECT * FROM work_states ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<WorkStateEntity>>

    @Query("SELECT * FROM work_states WHERE work_key = :workKey LIMIT 1")
    suspend fun get(workKey: String): WorkStateEntity?

    @Upsert
    suspend fun upsert(state: WorkStateEntity)

    @Query("DELETE FROM work_states WHERE work_key = :workKey")
    suspend fun delete(workKey: String)
}