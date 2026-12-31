// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.readaloud.app.domain.repository.FeedbackEvent
import org.readaloud.app.domain.repository.FeedbackTargetKind
import org.readaloud.app.domain.repository.RecommendationFeedbackRepository

/**
 * JVM-unit-test feedback store fake (discovery design section 2): records,
 * removes exactly one event, and imports legacy keys idempotently.
 */
class FakeRecommendationFeedbackRepository : RecommendationFeedbackRepository {

    val rows = MutableStateFlow<List<FeedbackEvent>>(emptyList())
    private var counter = 0

    override val events: Flow<List<FeedbackEvent>> = rows.map { it }

    override suspend fun record(
        targetKind: FeedbackTargetKind,
        targetKey: String,
        reasonGroupId: String?,
    ): FeedbackEvent {
        val event = FeedbackEvent(
            id = "evt-${counter++}",
            targetKind = targetKind,
            targetKey = targetKey,
            reasonGroupId = reasonGroupId,
            recordedAtEpochMs = 0L,
            legacyImport = false,
        )
        rows.value = rows.value + event
        return event
    }

    override suspend fun remove(eventId: String) {
        rows.value = rows.value.filterNot { it.id == eventId }
    }

    override suspend fun all(): List<FeedbackEvent> = rows.value

    override suspend fun importLegacy(keys: List<String>) {
        val existing = rows.value.filter { it.legacyImport }.map { it.targetKey }.toSet()
        keys.filter { it.isNotBlank() && it !in existing }.forEach { key ->
            rows.value = rows.value + FeedbackEvent(
                id = "legacy-${counter++}",
                targetKind = FeedbackTargetKind.CONNECTED_RECORDING,
                targetKey = key,
                reasonGroupId = null,
                recordedAtEpochMs = 0L,
                legacyImport = true,
            )
        }
    }

    override suspend fun suppressionKeys(): Set<String> = rows.value.map { it.targetKey }.toSet()
}
