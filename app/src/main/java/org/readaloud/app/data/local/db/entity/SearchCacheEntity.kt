// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Serialized search results keyed by "source:query:page". Serves offline results and
 * avoids repeated API calls within the TTL (Task 2.3).
 */
@Entity(tableName = "search_cache")
data class SearchCacheEntity(
    @PrimaryKey val key: String,
    val source: String,
    val query: String,
    @ColumnInfo(name = "results_json") val resultsJson: String,
    @ColumnInfo(name = "cached_at") val cachedAt: Long,
)