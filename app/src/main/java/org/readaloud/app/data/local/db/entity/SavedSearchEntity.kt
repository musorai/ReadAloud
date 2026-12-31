// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A saved, rerunnable search. The query is stored as JSON (SavedSearchQuery) so
 * filters/sort/scope evolve without a schema change; rerunning re-executes it,
 * it is never a frozen result list (product doc section 4.1).
 */
@Entity(tableName = "saved_searches")
data class SavedSearchEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "query_json") val queryJson: String,
    @ColumnInfo(name = "pinned_to_home") val pinnedToHome: Boolean = false,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)