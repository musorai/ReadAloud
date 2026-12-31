// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow

/**
 * On-device recommendation feedback events (discovery design section 2).
 * Dismissals persist as events; Undo removes exactly its event and the
 * ranking re-derives group weights from the remaining events.
 */
enum class FeedbackTargetKind { WORK, CONNECTED_RECORDING, EXTERNAL_LISTING }

data class FeedbackEvent(
    val id: String,
    val targetKind: FeedbackTargetKind,
    val targetKey: String,
    /** Null = no-reason dismissal: hides the target, never changes a weight. */
    val reasonGroupId: String?,
    val recordedAtEpochMs: Long,
    /** Imported from the pre-feature settings list: suppression without penalty. */
    val legacyImport: Boolean,
)

interface RecommendationFeedbackRepository {

    val events: Flow<List<FeedbackEvent>>

    /** Records one dismissal and returns the stored event (its id drives Undo). */
    suspend fun record(
        targetKind: FeedbackTargetKind,
        targetKey: String,
        reasonGroupId: String?,
    ): FeedbackEvent

    /** Undo: removes exactly this event. Other dismissals keep their effect. */
    suspend fun remove(eventId: String)

    suspend fun all(): List<FeedbackEvent>

    /**
     * Imports the legacy settings dismissal keys idempotently as
     * recording-level suppression rows with no taste penalty. Old keys keep
     * being read by callers until this import has consumed them.
     */
    suspend fun importLegacy(keys: List<String>)

    /** Every suppressed key (event target keys, including legacy rows). */
    suspend fun suppressionKeys(): Set<String>
}
