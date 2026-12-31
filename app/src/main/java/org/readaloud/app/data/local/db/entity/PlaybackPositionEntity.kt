// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

@Entity(tableName = "playback_positions", primaryKeys = ["book_id", "book_source"])
@kotlinx.serialization.Serializable
data class PlaybackPositionEntity(
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "book_source") val bookSource: String,
    @ColumnInfo(name = "chapter_id") val chapterId: String,
    @ColumnInfo(name = "position_ms") val positionMs: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    // Continue-listing removal (migration 10->11, additive): NULL = active.
    @ColumnInfo(name = "removed_at") val removedAt: Long? = null,
)