// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * A work the listener explicitly tracks for availability (unified catalogue
 * design 5.4). Tracking stores the verified work identity (or a clearly
 * scoped identity when a global match is not reliable) - never recording
 * progress: a tracked work gains no playback state, and discovering a
 * recording never transfers progress (design 5.4).
 */
data class TrackedWork(
    /** Work identity: the provider work key (e.g. the Open Library key). */
    val workKey: String,
    val title: String,
    val author: String? = null,
    /** Metadata provenance ("openlibrary"). */
    val provider: String,
    val trackedAt: Long,
    /** Last bounded recheck timestamp; null when never rechecked. */
    val lastCheckedAt: Long? = null,
    /**
     * Last recheck ATTEMPT timestamp, complete or not (review remediation
     * F8.7 review round): drives the rotation so a permanently failing
     * source cannot freeze the batch.
     */
    val lastAttemptedAt: Long? = null,
)