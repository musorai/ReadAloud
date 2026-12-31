// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One on-device recommendation-feedback event (discovery design section 2).
 * Dismissals are events, not toggles: Undo removes exactly its event and the
 * ranking re-derives group weights from the remaining events.
 *
 * - [targetKind] distinguishes Work (verified grouping), ConnectedRecording
 *   (loose per-recording) and ExternalListing (loose external result).
 * - A null [reasonGroupId] is a no-reason dismissal: it hides the target but
 *   never changes a group weight.
 * - [legacyImport] marks rows imported from the pre-existing settings
 *   `dismissed_recommendations` list (recording-level suppression, no taste
 *   penalty). Import is idempotent per [targetKey].
 */
@Entity(tableName = "recommendation_feedback_events")
@kotlinx.serialization.Serializable
data class RecommendationFeedbackEventEntity(
    @PrimaryKey val id: String,
    val targetKind: String,
    val targetKey: String,
    val reasonGroupId: String?,
    val recordedAt: Long,
    val legacyImport: Boolean,
)
