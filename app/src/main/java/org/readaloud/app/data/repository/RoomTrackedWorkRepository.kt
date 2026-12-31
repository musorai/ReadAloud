// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.TrackedWorkDao
import org.readaloud.app.data.local.db.entity.TrackedWorkEntity
import org.readaloud.app.domain.model.TrackedWork
import org.readaloud.app.domain.repository.TrackedWorkRepository

@Singleton
class RoomTrackedWorkRepository @Inject constructor(
    private val dao: TrackedWorkDao,
) : TrackedWorkRepository {

    override fun observeAll(): Flow<List<TrackedWork>> =
        dao.observeAll().map { list -> list.map { it.toDomain() } }

    override suspend fun nextForRecheck(limit: Int): List<TrackedWork> =
        dao.nextForRecheck(limit).map { it.toDomain() }

    override suspend fun get(workKey: String): TrackedWork? =
        dao.get(workKey)?.toDomain()

    override suspend fun track(work: TrackedWork) {
        dao.upsert(work.toEntity())
    }

    override suspend fun untrack(workKey: String) {
        dao.delete(workKey)
    }

    override suspend fun recordCheck(workKey: String, checkedAt: Long) {
        dao.recordCheck(workKey, checkedAt)
    }

    override suspend fun recordAttempt(workKey: String, attemptedAt: Long) {
        dao.recordAttempt(workKey, attemptedAt)
    }

    private fun TrackedWork.toEntity() = TrackedWorkEntity(
        workKey = workKey,
        title = title,
        author = author,
        provider = provider,
        trackedAt = trackedAt,
        lastCheckedAt = lastCheckedAt,
        lastAttemptedAt = lastAttemptedAt,
    )

    private fun TrackedWorkEntity.toDomain() = TrackedWork(
        workKey = workKey,
        title = title,
        author = author,
        provider = provider,
        trackedAt = trackedAt,
        lastCheckedAt = lastCheckedAt,
        lastAttemptedAt = lastAttemptedAt,
    )
}