// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A work the listener tracks for availability (unified catalogue design 5.4,
 * U6). Tracking stores the verified work identity only - never recording
 * progress or playback state. Additive table (migration 8->9); nothing
 * existing is touched.
 */
@Entity(tableName = "tracked_works")
data class TrackedWorkEntity(
    @PrimaryKey @ColumnInfo(name = "work_key") val workKey: String,
    val title: String,
    val author: String?,
    val provider: String,
    @ColumnInfo(name = "tracked_at") val trackedAt: Long,
    @ColumnInfo(name = "last_checked_at") val lastCheckedAt: Long?,
    /**
     * Last recheck ATTEMPT, complete or not (F8.7 review round, migration
     * 11->12): the rotation key. `last_checked_at` still marks complete
     * checks only.
     */
    @ColumnInfo(name = "last_attempted_at") val lastAttemptedAt: Long? = null,
)