// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.RecommendationFeedbackEventEntity

/** Feedback events (discovery design section 2): append, undo-exactly-one, list. */
@Dao
interface RecommendationFeedbackDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(event: RecommendationFeedbackEventEntity)

    /** Legacy import: IGNORE keeps the per-key idempotence across restarts. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(events: List<RecommendationFeedbackEventEntity>)

    @Query("DELETE FROM recommendation_feedback_events WHERE id = :eventId")
    suspend fun deleteById(eventId: String)

    @Query("SELECT * FROM recommendation_feedback_events ORDER BY recordedAt ASC")
    suspend fun all(): List<RecommendationFeedbackEventEntity>

    @Query("SELECT * FROM recommendation_feedback_events ORDER BY recordedAt ASC")
    fun observeAll(): Flow<List<RecommendationFeedbackEventEntity>>

    @Query("SELECT * FROM recommendation_feedback_events WHERE legacyImport = 1")
    suspend fun legacyRows(): List<RecommendationFeedbackEventEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM recommendation_feedback_events WHERE targetKey = :targetKey)")
    suspend fun hasAnyRow(targetKey: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM recommendation_feedback_events WHERE targetKey = :targetKey AND legacyImport = 1)")
    suspend fun hasLegacyRow(targetKey: String): Boolean

    @Query("DELETE FROM recommendation_feedback_events WHERE targetKey = :targetKey AND targetKind = :targetKind")
    suspend fun deleteByKey(targetKey: String, targetKind: String)
}
