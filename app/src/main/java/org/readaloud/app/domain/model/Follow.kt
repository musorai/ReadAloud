// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * The entity kinds a listener can follow (product doc section 4.3). Following is
 * explicit user intent, kept separate from inferred affinity, bookmarks, and
 * playback progress; unfollowing deletes no books, history, or downloads.
 */
enum class FollowEntityType {
    AUTHOR,
    SERIES,
    NARRATOR,
    GENRE,
    /**
     * Update-reason type (not a followable entity): a tracked work gained a
     * recording in the enabled sources (unified catalogue design 5.4). It
     * flows through the existing feed, mute and notification rules.
     */
    AVAILABILITY_FOUND,
    ;

    companion object {
        fun fromStored(value: String?): FollowEntityType? =
            entries.firstOrNull { it.name == value }
    }
}

/**
 * A followed entity. Identity is provider-scoped ([source] + [externalId]) so two
 * same-name authors on different sources never falsely merge (product doc section
 * 4.3); a cross-provider identity is only established through a trusted identifier
 * or enrichment, never a name match.
 */
data class Follow(
    val id: String,
    val type: FollowEntityType,
    val source: BookSource,
    val externalId: String,
    val displayName: String,
    val followedAt: Long,
    /**
     * Cross-provider series partner (Knigavuhe provider design 4, K3): the
     * matcher-verified counterpart listing on another source. Persisted so
     * the resolution costs one verification per follow, not a lookup per
     * lane rebuild. Null until resolved (or when no verified partner exists).
     */
    val partner: SeriesPartner? = null,
)

/** A verified cross-provider series identity (K3). */
data class SeriesPartner(
    val source: BookSource,
    val externalId: String,
    val name: String,
    val resolvedAt: Long,
)