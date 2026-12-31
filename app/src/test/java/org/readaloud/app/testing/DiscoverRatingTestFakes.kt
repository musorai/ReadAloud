// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.DetailRatingsController
import org.readaloud.app.data.repository.LiveRatingLookup
import org.readaloud.app.data.repository.RatingSnapshotStore
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.repository.ExternalChartsLoader
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.domain.repository.ProviderObservation
import org.readaloud.app.domain.repository.ProviderObservationRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.DiscoveryClock

internal class RecordingExternalChartsLoader : ExternalChartsLoader {
    val loadCalls = mutableListOf<String>()
    val ratingCalls = mutableListOf<Pair<ExternalProviderId, String>>()

    override suspend fun load(storefront: String): List<PopularRanking.Ranked.ChartRanked> {
        loadCalls += storefront
        throw AssertionError("network called")
    }

    override suspend fun loadRatings(
        provider: ExternalProviderId,
        storefront: String,
    ): List<ExternalListing> {
        ratingCalls += provider to storefront
        throw AssertionError("network called")
    }
}

internal class RecordingLiveLookup : LiveRatingLookup {
    val audibleCalls = mutableListOf<Pair<String, List<String>>>()
    val litresCalls = mutableListOf<Long>()

    override suspend fun audibleRatingsByAsins(
        storefront: String,
        asins: List<String>,
    ): List<SourceRatingEntry> {
        audibleCalls += storefront to asins
        return emptyList()
    }

    override suspend fun litresRatingById(id: Long): SourceRatingEntry? {
        litresCalls += id
        return null
    }
}

internal class MapProviderObservationRepo(
    private val nowMs: () -> Long = { 1_000_000L },
) : ProviderObservationRepository {
    val rows = mutableListOf<ProviderObservation>()
    val freshPartitionCalls = mutableListOf<Triple<String, String, ObservationKind>>()

    override suspend fun put(
        providerId: String,
        market: String,
        kind: ObservationKind,
        entityId: String,
        payloadJson: String,
        matcherVersion: String?,
        ttlMs: Long?,
    ) {
        rows.removeAll {
            it.providerId == providerId && it.market == market && it.kind == kind && it.entityId == entityId
        }
        val now = nowMs()
        rows += ProviderObservation(
            providerId = providerId,
            market = market,
            kind = kind,
            entityId = entityId,
            payloadJson = payloadJson,
            observedAtEpochMs = now,
            expiresAtEpochMs = now + (ttlMs ?: DAY_MS),
            matcherVersion = matcherVersion,
        )
    }

    override suspend fun fresh(
        providerId: String,
        market: String,
        kind: ObservationKind,
        entityId: String,
    ): ProviderObservation? = rows.firstOrNull {
        it.providerId == providerId && it.market == market && it.kind == kind &&
            it.entityId == entityId && it.expiresAtEpochMs > nowMs()
    }

    override suspend fun freshPartition(
        providerId: String,
        market: String,
        kind: ObservationKind,
    ): List<ProviderObservation> {
        freshPartitionCalls += Triple(providerId, market, kind)
        return rows.filter {
            it.providerId == providerId && it.market == market && it.kind == kind &&
                it.expiresAtEpochMs > nowMs()
        }
    }

    override suspend fun purgeExpired(currentMatcherVersion: String) {
        rows.removeAll { it.expiresAtEpochMs <= nowMs() }
    }

    private companion object {
        const val DAY_MS = 24L * 60L * 60L * 1000L
    }
}

internal fun testDetailRatingsController(
    settings: SettingsRepository,
    observations: ProviderObservationRepository,
    profileStore: DiscoveryProfileStore,
    clock: DiscoveryClock = DiscoveryClock { 1_000_000L },
    charts: ExternalChartsLoader = RecordingExternalChartsLoader(),
    live: LiveRatingLookup = RecordingLiveLookup(),
    snapshots: RatingSnapshotStore? = null,
): DetailRatingsController = DetailRatingsController(
    snapshots ?: RatingSnapshotStore(observations, Json { ignoreUnknownKeys = true }, clock),
    observations,
    settings,
    profileStore,
    charts,
    live,
    clock,
)
