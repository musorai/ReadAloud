// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Cached/landmarked book. Composite primary key (id, source) because IDs are only
 * unique within a source (LibriVox project id vs akniga book id can collide).
 * [source] is stored as the BookSource enum name.
 */
@Entity(tableName = "books", primaryKeys = ["id", "source"])
data class BookEntity(
    val id: String,
    @ColumnInfo(name = "source") val source: String,
    val title: String,
    val author: String,
    val genre: String?,
    val description: String?,
    @ColumnInfo(name = "cover_url") val coverUrl: String?,
    @ColumnInfo(name = "duration_ms") val durationMs: Long?,
    @ColumnInfo(name = "source_url") val sourceUrl: String? = null,
    @ColumnInfo(name = "is_bookmarked") val isBookmarked: Boolean = false,
    @ColumnInfo(name = "is_pinned") val isPinned: Boolean = false,
    @ColumnInfo(name = "last_played_at") val lastPlayedAt: Long? = null,
    @ColumnInfo(name = "cached_at") val cachedAt: Long? = null,

    // --- Phase 10 discovery columns (additive migration 2->3; see DatabaseModule) ---
    /** Normalised language tag; null = unknown. */
    val language: String? = null,
    /** Source-native language representation used for server-side filters. */
    @ColumnInfo(name = "language_native") val languageNative: String? = null,
    val narrator: String? = null,
    /** [org.readaloud.app.domain.model.NarrationType] name; null maps to UNKNOWN. */
    @ColumnInfo(name = "narration_type") val narrationType: String? = null,
    /** JSON-encoded list of genre names (see LocalMappers); the full list, while
     *  [genre] above stays the single primary value. */
    val genres: String? = null,
    @ColumnInfo(name = "series_name") val seriesName: String? = null,
    @ColumnInfo(name = "series_id") val seriesId: String? = null,
    @ColumnInfo(name = "series_position") val seriesPosition: String? = null,
    @ColumnInfo(name = "published_year") val publishedYear: Int? = null,
    @ColumnInfo(name = "release_date") val releaseDate: Long? = null,
    @ColumnInfo(name = "added_at") val addedAt: Long? = null,
    /** Stable first-observed date; never refreshed on re-cache (unlike cached_at). */
    @ColumnInfo(name = "first_seen_at") val firstSeenAt: Long? = null,
    @ColumnInfo(name = "work_key") val workKey: String? = null,
)