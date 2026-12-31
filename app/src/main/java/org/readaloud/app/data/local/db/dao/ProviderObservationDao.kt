// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.readaloud.app.data.local.db.entity.ProviderObservationEntity

/**
 * Public-provider observation cache (discovery design section 8). Expiry is
 * enforced by the repository against its clock; the DAO only stores, reads by
 * partition and purges.
 */
@Dao
interface ProviderObservationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(observation: ProviderObservationEntity)

    @Query(
        "SELECT * FROM provider_observations WHERE providerId = :providerId AND market = :market " +
            "AND entityKind = :entityKind AND entityId = :entityId",
    )
    suspend fun get(
        providerId: String,
        market: String,
        entityKind: String,
        entityId: String,
    ): ProviderObservationEntity?

    @Query(
        "SELECT * FROM provider_observations WHERE providerId = :providerId AND market = :market " +
            "AND entityKind = :entityKind AND expiresAt > :nowEpochMs",
    )
    suspend fun getFreshPartition(
        providerId: String,
        market: String,
        entityKind: String,
        nowEpochMs: Long,
    ): List<ProviderObservationEntity>

    @Query("DELETE FROM provider_observations WHERE expiresAt <= :nowEpochMs")
    suspend fun purgeExpired(nowEpochMs: Long)

    @Query("DELETE FROM provider_observations WHERE entityKind = 'AMBIGUOUS' AND matcherVersion != :matcherVersion")
    suspend fun purgeStaleMatcherVersions(matcherVersion: String)
}
