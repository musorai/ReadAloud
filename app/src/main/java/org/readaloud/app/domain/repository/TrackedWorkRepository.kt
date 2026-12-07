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

    suspend fun get(workKey: String): TrackedWork?

    suspend fun track(work: TrackedWork)

    suspend fun untrack(workKey: String)

    /** Records a completed recheck timestamp. */
    suspend fun recordCheck(workKey: String, checkedAt: Long)
}