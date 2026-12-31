// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.readaloud.app.data.local.db.entity.SearchCacheEntity

@Dao
interface SearchCacheDao {

    @Query("SELECT * FROM search_cache WHERE key = :key AND cached_at >= :minCachedAt")
    suspend fun getFresh(key: String, minCachedAt: Long): SearchCacheEntity?

    @Query("SELECT * FROM search_cache WHERE key = :key")
    suspend fun getAny(key: String): SearchCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SearchCacheEntity)

    @Query("DELETE FROM search_cache WHERE cached_at < :maxAge")
    suspend fun deleteExpired(maxAge: Long)

    @Query("DELETE FROM search_cache")
    suspend fun clear()
}