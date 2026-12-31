// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.TrackedWork

/**
 * Availability tracking (unified catalogue design 5.4): explicit track/
 * untrack of a metadata-only work, bounded rechecks, and deduplicated
 * availability updates. Recording progress never transfers to a tracked
 * work.
 */
interface TrackedWorkRepository {

    fun observeAll(): Flow<List<TrackedWork>>

    /**
     * The next bounded recheck batch (F8.7/M43): at most [limit] works,
     * least recently checked first (NULL lastCheckedAt first), so scans
     * rotate through the tracked list.
     */
    suspend fun nextForRecheck(limit: Int): List<TrackedWork>

    suspend fun get(workKey: String): TrackedWork?

    suspend fun track(work: TrackedWork)

    suspend fun untrack(workKey: String)

    /** Records a completed recheck timestamp. */
    suspend fun recordCheck(workKey: String, checkedAt: Long)

    /** Records a recheck attempt (complete or not); drives the rotation. */
    suspend fun recordAttempt(workKey: String, attemptedAt: Long)
}