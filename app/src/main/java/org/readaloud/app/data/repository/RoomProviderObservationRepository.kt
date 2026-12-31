// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import org.readaloud.app.data.local.db.dao.ProviderObservationDao
import org.readaloud.app.data.local.db.entity.ProviderObservationEntity
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.domain.repository.ProviderObservation
import org.readaloud.app.domain.repository.ProviderObservationRepository
import org.readaloud.app.util.DiscoveryClock

/**
 * Room-backed public-observation cache with the design's exact TTLs
 * (discovery design section 8). Failures and timeouts never produce rows —
 * only confirmed outcomes are stored, so a provider outage can never serve a
 * negative-cache answer.
 */
@Singleton
class RoomProviderObservationRepository @Inject constructor(
    private val dao: ProviderObservationDao,
    private val clock: DiscoveryClock,
) : ProviderObservationRepository {

    override suspend fun put(
        providerId: String,
        market: String,
        kind: ObservationKind,
        entityId: String,
        payloadJson: String,
        matcherVersion: String?,
        ttlMs: Long?,
    ) {
        val now = clock.nowEpochMs()
        dao.upsert(
            ProviderObservationEntity(
                providerId = providerId,
                market = market,
                entityKind = kind.name,
                entityId = entityId,
                payloadJson = payloadJson,
                observedAt = now,
                expiresAt = now + (ttlMs ?: defaultTtlMs(kind)),
                matcherVersion = matcherVersion,
            ),
        )
    }

    override suspend fun fresh(
        providerId: String,
        market: String,
        kind: ObservationKind,
        entityId: String,
    ): ProviderObservation? =
        // Freshness is the expiry check; stale matcher VERSIONS are pruned by
        // purgeExpired(currentMatcherVersion), not re-checked here.
        dao.get(providerId, market, kind.name, entityId)
            ?.takeIf { it.expiresAt > clock.nowEpochMs() }
            ?.toModel()

    override suspend fun freshPartition(
        providerId: String,
        market: String,
        kind: ObservationKind,
    ): List<ProviderObservation> =
        dao.getFreshPartition(providerId, market, kind.name, clock.nowEpochMs())
            .map { it.toModel() }

    override suspend fun purgeExpired(currentMatcherVersion: String) {
        val now = clock.nowEpochMs()
        dao.purgeExpired(now)
        dao.purgeStaleMatcherVersions(currentMatcherVersion)
    }

    private fun ProviderObservationEntity.toModel() = ProviderObservation(
        providerId = providerId,
        market = market,
        kind = ObservationKind.valueOf(entityKind),
        entityId = entityId,
        payloadJson = payloadJson,
        observedAtEpochMs = observedAt,
        expiresAtEpochMs = expiresAt,
        matcherVersion = matcherVersion,
    )

    companion object {
        /** Design section 8 limits. Controlled-time tests pin every one. */
        const val NO_MATCH_TTL_MS = 15L * 60 * 1000
        const val AMBIGUOUS_TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val LISTING_TTL_MS = 24L * 60 * 60 * 1000
        const val CHART_TTL_MS = 24L * 60 * 60 * 1000
        const val RATING_TTL_MS = 24L * 60 * 60 * 1000

        fun defaultTtlMs(kind: ObservationKind): Long = when (kind) {
            ObservationKind.NO_MATCH -> NO_MATCH_TTL_MS
            ObservationKind.AMBIGUOUS -> AMBIGUOUS_TTL_MS
            ObservationKind.LISTING -> LISTING_TTL_MS
            ObservationKind.CHART -> CHART_TTL_MS
            ObservationKind.RATING -> RATING_TTL_MS
        }
    }
}
