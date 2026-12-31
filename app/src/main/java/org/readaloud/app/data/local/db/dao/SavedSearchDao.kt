// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.SavedSearchEntity

@Dao
interface SavedSearchDao {

    @Query("SELECT * FROM saved_searches ORDER BY created_at DESC")
    fun observeAll(): Flow<List<SavedSearchEntity>>

    @Query("SELECT * FROM saved_searches WHERE pinned_to_home = 1 ORDER BY created_at DESC")
    fun observePinned(): Flow<List<SavedSearchEntity>>

    @Query("SELECT * FROM saved_searches WHERE id = :id")
    suspend fun getById(id: String): SavedSearchEntity?

    @Upsert
    suspend fun upsert(search: SavedSearchEntity)

    @Query("UPDATE saved_searches SET pinned_to_home = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    @Query("DELETE FROM saved_searches WHERE id = :id")
    suspend fun deleteById(id: String)
}