// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.RecommendationFeedbackDao
import org.readaloud.app.data.local.db.entity.RecommendationFeedbackEventEntity
import org.readaloud.app.domain.repository.FeedbackEvent
import org.readaloud.app.domain.repository.FeedbackTargetKind
import org.readaloud.app.domain.repository.RecommendationFeedbackRepository
import org.readaloud.app.util.DiscoveryClock

/**
 * Room-backed feedback event store (discovery design section 2). The store is
 * append + delete-exactly-one; weight derivation lives in the ranking engine,
 * which reads the remaining events after every change.
 */
@Singleton
class RoomRecommendationFeedbackRepository @Inject constructor(
    private val dao: RecommendationFeedbackDao,
    private val clock: DiscoveryClock,
) : RecommendationFeedbackRepository {

    override val events: Flow<List<FeedbackEvent>> =
        dao.observeAll().map { rows -> rows.map { it.toModel() } }

    override suspend fun record(
        targetKind: FeedbackTargetKind,
        targetKey: String,
        reasonGroupId: String?,
    ): FeedbackEvent {
        val entity = RecommendationFeedbackEventEntity(
            id = UUID.randomUUID().toString(),
            targetKind = targetKind.name,
            targetKey = targetKey,
            reasonGroupId = reasonGroupId,
            recordedAt = clock.nowEpochMs(),
            legacyImport = false,
        )
        dao.insert(entity)
        return entity.toModel()
    }

    override suspend fun remove(eventId: String) {
        dao.deleteById(eventId)
    }

    override suspend fun all(): List<FeedbackEvent> = dao.all().map { it.toModel() }

    override suspend fun importLegacy(keys: List<String>) {
        // Idempotent per key AND per event: a key that was JUST dismissed
        // (a non-legacy event exists) must not gain a duplicate legacy row.
        val missing = keys.filter { it.isNotBlank() && !dao.hasAnyRow(it) }
        if (missing.isEmpty()) return
        val now = clock.nowEpochMs()
        dao.insertAll(
            missing.map { key ->
                RecommendationFeedbackEventEntity(
                    id = UUID.randomUUID().toString(),
                    targetKind = FeedbackTargetKind.CONNECTED_RECORDING.name,
                    targetKey = key,
                    reasonGroupId = null,
                    recordedAt = now,
                    legacyImport = true,
                )
            },
        )
    }

    override suspend fun suppressionKeys(): Set<String> =
        dao.all().map { it.targetKey }.toSet()

    private fun RecommendationFeedbackEventEntity.toModel() = FeedbackEvent(
        id = id,
        targetKind = FeedbackTargetKind.valueOf(targetKind),
        targetKey = targetKey,
        reasonGroupId = reasonGroupId,
        recordedAtEpochMs = recordedAt,
        legacyImport = legacyImport,
    )
}
