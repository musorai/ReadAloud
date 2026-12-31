// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A cached enrichment result with provenance (plan Task 16.1). Keyed by
 * "SOURCE:bookId"; an ambiguous match is stored with a null work_key so the
 * lookup is not repeated and nothing merges on a guess.
 */
@Entity(tableName = "enrichment")
data class EnrichmentEntity(
    @PrimaryKey @ColumnInfo(name = "book_key") val bookKey: String,
    @ColumnInfo(name = "work_key") val workKey: String?,
    val title: String?,
    @ColumnInfo(name = "first_publish_year") val firstPublishYear: Int?,
    val source: String,
    val confidence: String,
    @ColumnInfo(name = "verified_at") val verifiedAt: Long,
)