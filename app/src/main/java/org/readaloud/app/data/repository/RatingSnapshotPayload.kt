// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import org.readaloud.app.domain.model.RANK_SNAPSHOT_DEFAULT

@kotlinx.serialization.Serializable
internal data class RatingSnapshotPayload(
    val providerId: String,
    val storefront: String,
    val label: String,
    val listingId: String,
    val title: String = "",
    val author: String? = null,
    val language: String? = null,
    val score: Double,
    val scale: Double = 5.0,
    val voteCount: Int? = null,
    val scope: String,
    val dimension: String? = null,
    val workKey: String? = null,
    val narrator: String? = null,
    val detailUrl: String? = null,
    val rankFreshness: Int = RANK_SNAPSHOT_DEFAULT,
    val observedAtEpochMs: Long = 0L,
)
