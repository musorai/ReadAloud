// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryMatcher
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.model.isValidProviderRatingUrl
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.domain.repository.ProviderObservation
import org.readaloud.app.domain.repository.ProviderObservationRepository
import org.readaloud.app.util.DiscoveryClock

/** Stores published public ratings as 24-hour provider observations. */
@Singleton
class RatingSnapshotStore @Inject constructor(
    private val observations: ProviderObservationRepository,
    private val json: Json,
    private val clock: DiscoveryClock,
) {
    private val purgeMutex = Mutex()
    private var lastPurgeEpochMs: Long? = null

    suspend fun save(entries: List<SourceRatingEntry>) = withContext(Dispatchers.IO) {
        entries.filter { it.isPublished() && !it.listingId.isNullOrBlank() }.forEach { entry ->
            val listingId = checkNotNull(entry.listingId)
            val entityId = if (entry.rating.scope == RatingScope.RECORDING) {
                "rec:$listingId"
            } else {
                "work:${entry.workKey?.takeIf { it.isNotBlank() } ?: listingId}"
            }
            val payload = RatingSnapshotPayload(
                providerId = entry.providerId,
                storefront = entry.storefront,
                label = entry.label,
                listingId = listingId,
                title = entry.title,
                author = entry.author,
                language = entry.language,
                score = entry.rating.score,
                scale = entry.rating.scale,
                voteCount = entry.rating.voteCount,
                scope = entry.rating.scope.name,
                dimension = entry.rating.dimension,
                workKey = entry.workKey,
                narrator = entry.narrator,
                detailUrl = verifiedRatingUrl(entry.providerId, entry.detailUrl),
                rankFreshness = entry.rankFreshness,
                observedAtEpochMs = entry.observedAtEpochMs.takeIf { it > 0L }
                    ?: clock.nowEpochMs(),
            )
            val existing = observations.fresh(
                providerId = entry.providerId,
                market = entry.storefront,
                kind = ObservationKind.RATING,
                entityId = entityId,
            )
            val existingPayload = existing?.let { row ->
                try {
                    json.decodeFromString(RatingSnapshotPayload.serializer(), row.payloadJson)
                } catch (e: Exception) {
                    null
                }
            }
            if (existingPayload == null || payload.strictlyBeats(existingPayload)) {
                observations.put(
                    providerId = entry.providerId,
                    market = entry.storefront,
                    kind = ObservationKind.RATING,
                    entityId = entityId,
                    payloadJson = json.encodeToString(RatingSnapshotPayload.serializer(), payload),
                    matcherVersion = null,
                    ttlMs = null,
                )
            }
        }
    }

    /**
     * Reads only requested provider/market partitions. The Room query has no SQL LIMIT;
     * sorting and capping each fresh partition before decoding bounds JSON work and index size.
     */
    suspend fun freshForProviders(
        marketsByProvider: Map<String, Set<String>>,
    ): List<SourceRatingEntry> = withContext(Dispatchers.Default) {
        marketsByProvider.flatMap { (providerId, markets) ->
            markets.flatMap { market ->
                observations.freshPartition(providerId, market, ObservationKind.RATING)
                    .sortedByDescending { it.observedAtEpochMs }
                    .take(MAX_ROWS_PER_PARTITION)
                    .mapNotNull(::decode)
            }
        }
    }

    suspend fun maybePurgeExpired(nowMs: Long = clock.nowEpochMs()) {
        purgeMutex.withLock {
            val last = lastPurgeEpochMs
            if (last == null || nowMs - last >= PURGE_INTERVAL_MS) {
                lastPurgeEpochMs = nowMs
                observations.purgeExpired(DiscoveryMatcher.MATCHER_VERSION)
            }
        }
    }

    private fun decode(row: ProviderObservation): SourceRatingEntry? = try {
        val payload = json.decodeFromString(RatingSnapshotPayload.serializer(), row.payloadJson)
        val entry = SourceRatingEntry(
            providerId = payload.providerId,
            storefront = payload.storefront,
            label = payload.label,
            rating = AttributedRating(
                provider = payload.label,
                score = payload.score,
                scale = payload.scale,
                voteCount = payload.voteCount,
                scope = RatingScope.valueOf(payload.scope),
                dimension = payload.dimension,
            ),
            title = payload.title,
            author = payload.author,
            language = payload.language,
            source = runCatching { BookSource.valueOf(payload.providerId) }.getOrNull(),
            workKey = payload.workKey,
            detailUrl = verifiedRatingUrl(payload.providerId, payload.detailUrl),
            narrator = payload.narrator,
            listingId = payload.listingId,
            observedAtEpochMs = payload.observedAtEpochMs.takeIf { it > 0L }
                ?: row.observedAtEpochMs,
            rankFreshness = payload.rankFreshness,
        )
        entry.takeIf { it.isPublished() }
    } catch (e: Exception) {
        null
    }

    private fun verifiedRatingUrl(providerId: String, url: String?): String? =
        url?.takeIf { isValidProviderRatingUrl(providerId, it) }

    private fun RatingSnapshotPayload.strictlyBeats(existing: RatingSnapshotPayload): Boolean {
        if (rankFreshness != existing.rankFreshness) return rankFreshness > existing.rankFreshness
        if (observedAtEpochMs != existing.observedAtEpochMs) {
            return observedAtEpochMs > existing.observedAtEpochMs
        }
        return (voteCount ?: 0) > (existing.voteCount ?: 0)
    }

    private companion object {
        const val MAX_ROWS_PER_PARTITION = 300
        const val PURGE_INTERVAL_MS = 24L * 60L * 60L * 1000L
    }
}
