// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One consolidated update event (plan Task 15.3). The id is deterministic
 * ("SOURCE:bookId:REASON_TYPE"), so rescans are idempotent: an existing event
 * is never duplicated and its seen/dismissed state is never reset.
 */
@Entity(tableName = "update_events")
data class UpdateEventEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "book_source") val bookSource: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    val title: String,
    val author: String?,
    @ColumnInfo(name = "reason_type") val reasonType: String,
    @ColumnInfo(name = "reason_label") val reasonLabel: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val seen: Boolean,
    val dismissed: Boolean,
)