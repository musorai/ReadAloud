// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.FollowEntity

@Dao
interface FollowDao {

    @Query("SELECT * FROM follows ORDER BY followed_at DESC")
    fun observeAll(): Flow<List<FollowEntity>>

    @Query("SELECT * FROM follows WHERE type = :type ORDER BY followed_at DESC")
    fun observeByType(type: String): Flow<List<FollowEntity>>

    @Query("SELECT * FROM follows WHERE type = :type AND source = :source AND external_id = :externalId LIMIT 1")
    suspend fun get(type: String, source: String, externalId: String): FollowEntity?

    @Upsert
    suspend fun upsert(follow: FollowEntity)

    @Query("DELETE FROM follows WHERE type = :type AND source = :source AND external_id = :externalId")
    suspend fun delete(type: String, source: String, externalId: String)

    @Query(
        "UPDATE follows SET partner_source = :partnerSource, partner_external_id = :partnerExternalId, " +
            "partner_name = :partnerName, partner_resolved_at = :partnerResolvedAt " +
            "WHERE type = :type AND source = :source AND external_id = :externalId",
    )
    suspend fun updatePartner(
        type: String,
        source: String,
        externalId: String,
        partnerSource: String?,
        partnerExternalId: String?,
        partnerName: String?,
        partnerResolvedAt: Long?,
    )
}