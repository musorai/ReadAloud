// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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

    /**
     * The bounded recheck batch (review remediation F8.7, finding M43; F8.7
     * review round): the least recently ATTEMPTED works first, so successive
     * scans rotate through the tracked list even when a source fails on
     * every attempt - `last_checked_at` alone would freeze the batch on the
     * same ten works forever. Ties break on the oldest track. Plain `ASC`
     * sorts NULL (`never attempted`) first on the SQLite 3.22 that minSdk 29
     * ships - exactly the works that deserve the first look.
     */
    @Query(
        "SELECT * FROM tracked_works ORDER BY last_attempted_at ASC, tracked_at ASC LIMIT :limit",
    )
    suspend fun nextForRecheck(limit: Int): List<TrackedWorkEntity>

    @Upsert
    suspend fun upsert(work: TrackedWorkEntity)

    @Query("DELETE FROM tracked_works WHERE work_key = :workKey")
    suspend fun delete(workKey: String)

    @Query("UPDATE tracked_works SET last_checked_at = :checkedAt WHERE work_key = :workKey")
    suspend fun recordCheck(workKey: String, checkedAt: Long)

    /** Records a recheck ATTEMPT (complete or not); drives the rotation. */
    @Query("UPDATE tracked_works SET last_attempted_at = :attemptedAt WHERE work_key = :workKey")
    suspend fun recordAttempt(workKey: String, attemptedAt: Long)
}