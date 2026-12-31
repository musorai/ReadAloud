// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A tracked series. Identity is provider-scoped: the unique index on
 * (source, external_id) keeps same-name series on different sources apart,
 * and the deterministic id (source:externalId) keeps upserts idempotent.
 */
@Entity(
    tableName = "series",
    indices = [Index(value = ["source", "external_id"], unique = true)],
)
data class SeriesEntity(
    @PrimaryKey val id: String,
    val source: String,
    @ColumnInfo(name = "external_id") val externalId: String,
    val name: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * One book's membership in a series. The composite primary key allows the
 * same book in several series (multi-series membership); [position] is the
 * provider's verbatim sequence label and stays nullable (unknown is valid);
 * [orderIndex] preserves the provider's own ordering, never a derived guess.
 */
@Entity(tableName = "series_books", primaryKeys = ["series_id", "book_source", "book_id"])
data class SeriesBookEntity(
    @ColumnInfo(name = "series_id") val seriesId: String,
    @ColumnInfo(name = "book_source") val bookSource: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    /** Provider sequence label, verbatim ("1.5" stays "1.5"); null = unknown. */
    val position: String?,
    @ColumnInfo(name = "order_index") val orderIndex: Int,
    @ColumnInfo(name = "added_at") val addedAt: Long,
)

/**
 * Work-level "read elsewhere" state (plan Task 13.3): explicitly reversible,
 * never playback progress. Keyed by the stable work identity (workKey).
 */
@Entity(tableName = "work_states")
@kotlinx.serialization.Serializable
data class WorkStateEntity(
    @PrimaryKey @ColumnInfo(name = "work_key") val workKey: String,
    @ColumnInfo(name = "read_elsewhere") val readElsewhere: Boolean,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)