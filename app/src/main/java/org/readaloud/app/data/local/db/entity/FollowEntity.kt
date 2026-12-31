// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A followed entity (author/series/narrator/genre). The unique index on
 * (type, source, external_id) enforces provider-scoped identity: the same
 * external id on two sources, or two types on one source, are distinct follows,
 * and re-following the same entity is idempotent (product doc section 4.3).
 */
@Entity(
    tableName = "follows",
    indices = [Index(value = ["type", "source", "external_id"], unique = true)],
)
@kotlinx.serialization.Serializable
data class FollowEntity(
    @PrimaryKey val id: String,
    val type: String,
    val source: String,
    @ColumnInfo(name = "external_id") val externalId: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "followed_at") val followedAt: Long,
    // K3 cross-provider series partner (migration 9->10, additive):
    @ColumnInfo(name = "partner_source") val partnerSource: String? = null,
    @ColumnInfo(name = "partner_external_id") val partnerExternalId: String? = null,
    @ColumnInfo(name = "partner_name") val partnerName: String? = null,
    @ColumnInfo(name = "partner_resolved_at") val partnerResolvedAt: Long? = null,
)