// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.domain.model.qualifiesForTopRated
import org.readaloud.app.domain.repository.ExternalChartRepository
import org.readaloud.app.domain.repository.ExternalChartsLoader
import org.readaloud.app.domain.repository.ObservationKind
import org.readaloud.app.util.DiscoveryClock
import org.readaloud.app.util.catching

/**
 * The provider-published popularity charts behind the Popular lane's
 * external rows (discovery design section 6; capability matrix chart rows).
 *
 * - Only storefront-partitioned, QUERY-LESS chart requests happen here —
 *   no user query exists to send, and nothing about the user is attached.
 * - Per-provider failures isolate: one outage cannot remove another
 *   provider's charts, and a fully failed fetch leaves the lane's local
 *   content untouched.
 * - Composed entries are deduplicated by provider + measure + listing id
 *   within each chart (`load` additionally collapses a title repeated
 *   across measures) and carry their feed position: the provider's own order.
 * - Native provider feed order is preserved per measure: rows are NEVER
 *   re-sorted by rating or vote count here. AUDIBLE_BESTSELLERS is
 *   released-only with no vote/rating gate; AUDIBLE_TOP_RATED and other
 *   measures apply published-rating vote eligibility and Audible release
 *   filtering.
 * - Every fresh fetch RETAINS its rows as ObservationKind.CHART observations
 *   (the reserved chart kind, 24h TTL) so the shared book view can resolve a
 *   tapped chart row without a new external request. CHART rows never join
 *   the mixed-mode For-you lane — that reads the LISTING partition only.
 * - A NON-EMPTY composition is memory-cached per storefront (charts churn
 *   slowly; verified stable across repeated runs). A failed/empty fetch is
 *   NEVER cached — the orchestrator's no-negative-cache precedent.
 */
@Singleton
class DefaultExternalChartsLoader @Inject constructor(
    private val repositories: Set<@JvmSuppressWildcards ExternalChartRepository>,
    private val clock: DiscoveryClock,
    private val observations: org.readaloud.app.domain.repository.ProviderObservationRepository,
    private val json: Json,
    private val ratingFeeds: PublicRatingFeeds = PublicRatingFeeds { _, _ -> emptyList() },
) : ExternalChartsLoader {

    private data class Cached(val fetchedAtEpochMs: Long, val entries: List<PopularRanking.Ranked.ChartRanked>)

    private val cache = HashMap<String, Cached>()

    private val ratingsCache = mutableMapOf<Pair<ExternalProviderId, String>, Pair<Long, List<ExternalListing>>>()

    override suspend fun loadRatings(provider: ExternalProviderId, storefront: String): List<ExternalListing> {
        val key = provider to if (provider == ExternalProviderId.GOODREADS) "GLOBAL" else storefront
        synchronized(ratingsCache) {
            ratingsCache[key]?.takeIf { clock.nowEpochMs() - it.first < TTL_MS }?.let { return it.second }
        }
        val listings = ratingFeeds.fetch(provider, storefront).filter {
            it.provider == provider && it.storefront == key.second && it.rating?.isPublished() == true
        }.distinctBy { it.listingId }
        val measure = PopularRanking.Measure.RATING
        for (listing in listings) retain(listing, measure, chartObservationKey(measure.name, listing.listingId))
        if (listings.isNotEmpty()) synchronized(ratingsCache) {
            ratingsCache[key] = clock.nowEpochMs() to listings
        }
        return listings
    }

    override suspend fun load(storefront: String): List<PopularRanking.Ranked.ChartRanked> =
        loadNative(storefront).distinctBy { it.listing.provider to it.listing.listingId }
            .mapIndexed { index, entry -> entry.copy(feedPosition = index) }

    override suspend fun loadNative(storefront: String): List<PopularRanking.Ranked.ChartRanked> {
        synchronized(cache) {
            cache[storefront]?.takeIf { clock.nowEpochMs() - it.fetchedAtEpochMs < TTL_MS }
                ?.let { return it.entries }
        }
        val entries = compose(storefront)
        if (entries.isNotEmpty()) {
            synchronized(cache) { cache[storefront] = Cached(clock.nowEpochMs(), entries) }
        }
        return entries
    }

    private suspend fun compose(storefront: String): List<PopularRanking.Ranked.ChartRanked> {
        val entries = mutableListOf<PopularRanking.Ranked.ChartRanked>()
        val zone = java.time.ZoneId.of(if (storefront == "US") "America/Los_Angeles" else "Europe/London")
        val today = java.time.Instant.ofEpochMilli(clock.nowEpochMs()).atZone(zone).toLocalDate()
        val seen = HashSet<String>()
        // Deterministic provider order: the multibinding set has no contract
        // on iteration order, and feed positions must not shuffle per load.
        for (repo in repositories.filter { it.supports(storefront) }.sortedBy { it.provider.name }) {
            val charts = try {
                repo.charts(storefront)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Provider failure isolates; the other providers still land.
                // catching keeps android.util.Log JVM-test-safe (not mocked;
                // the UnifiedDiscoveryRepository precedent).
                catching {
                    android.util.Log.w(TAG, "Charts unavailable for ${repo.provider.name}: ${e.message}")
                }
                null
            } ?: continue
            for (chart in charts) {
                val isBestsellers = chart.measure == PopularRanking.Measure.AUDIBLE_BESTSELLERS
                for ((index, listing) in chart.listings.withIndex()) {
                    if (isBestsellers) {
                        // Sales rank stands on its own: unrated and low-vote titles stay
                        // in native order, only unreleased/preorder rows drop out.
                        if ((listing.releaseDate ?: continue) > today) continue
                    } else {
                        if (listing.rating?.qualifiesForTopRated() != true) continue
                        // Even a rated preorder is ineligible. Never infer publication
                        // from the popularity of a series or from an unrated placeholder.
                        if (repo.provider == ExternalProviderId.AUDIBLE &&
                            (listing.releaseDate ?: continue) > today
                        ) continue
                    }
                    val key = "${repo.provider.name}:${chart.measure.name}:${listing.listingId}"
                    if (!seen.add(key)) continue
                    entries += PopularRanking.Ranked.ChartRanked(
                        listing = listing,
                        measure = chart.measure,
                        feedPosition = chart.sourcePositions[listing.listingId] ?: index,
                        observedAt = clock.nowEpochMs(),
                    )
                }
            }
        }
        // Retain the fresh composition for the shared book view (the chart
        // kind, 24h TTL). Only fresh fetches retain; cache hits skip.
        for (entry in entries) {
            retain(entry.listing, entry.measure, chartObservationKey(entry.measure.name, entry.listing.listingId))
        }
        // Keep the plain key for older routes and ordinary listing lookups.
        for (entry in entries.distinctBy { it.listing.provider to it.listing.listingId }) {
            retain(entry.listing, entry.measure, entry.listing.listingId)
        }
        return entries
    }

    override suspend fun loadGenreTopRated(
        genreId: String,
        storefront: String,
    ): List<PopularRanking.Ranked.ChartRanked> {
        val categoryId = org.readaloud.app.domain.model.InterestGenreMatcher.audibleCategoryId(genreId) ?: return emptyList()
        val repo = repositories.filterIsInstance<org.readaloud.app.data.remote.audible.AudibleChartRepository>()
            .firstOrNull { it.supports(storefront) } ?: return emptyList()
        val zone = java.time.ZoneId.of(if (storefront == "US") "America/Los_Angeles" else "Europe/London")
        val today = java.time.Instant.ofEpochMilli(clock.nowEpochMs()).atZone(zone).toLocalDate()
        val listings = try {
            repo.genreTopRated(storefront, categoryId, size = 50)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            catching { android.util.Log.w(TAG, "Genre Top rated unavailable for $genreId: ${e.message}") }
            return emptyList()
        }
        val rows = listings.filter { listing ->
            listing.rating?.qualifiesForTopRated() == true &&
                listing.releaseDate?.let { it <= today } != false &&
                org.readaloud.app.domain.model.InterestGenreMatcher.matchesLabels(listing.genres, listOf(genreId))
        }.distinctBy { it.listingId }
        for (listing in rows) {
            retain(listing, PopularRanking.Measure.AUDIBLE_TOP_RATED, chartObservationKey(PopularRanking.Measure.AUDIBLE_TOP_RATED.name, listing.listingId))
        }
        return rows.mapIndexed { index, listing ->
            PopularRanking.Ranked.ChartRanked(
                listing = listing,
                measure = PopularRanking.Measure.AUDIBLE_TOP_RATED,
                feedPosition = index,
                observedAt = clock.nowEpochMs(),
            )
        }
    }

    private suspend fun retain(listing: ExternalListing, measure: PopularRanking.Measure, key: String) {
        val payload = ChartListingPayload(
            title = listing.title,
            author = listing.author,
            detailUrl = listing.detailUrl,
            narrator = listing.narrator,
            coverUrl = listing.coverUrl,
            series = listing.series,
            summary = listing.summary,
            genres = listing.genres,
            language = listing.language,
            measure = measure.name,
            ratingScore = listing.rating?.score,
            ratingScale = listing.rating?.scale,
            ratingVotes = listing.rating?.voteCount,
        )
        try {
            observations.put(
                listing.provider.name,
                listing.storefront,
                ObservationKind.CHART,
                key,
                json.encodeToString(ChartListingPayload.serializer(), payload),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A retention failure must never take the lane down: the row is
            // already composed for this session; the shared view degrades to
            // its missing state after the TTL window.
            catching {
                android.util.Log.w(TAG, "chart row retention failed: ${e.message}")
            }
        }
    }

    /**
     * The retained chart-row payload: the shared book view's minimal
     * external shape plus the card's published evidence (narrator, cover,
     * attributed rating with its scale and vote count, the provider's own
     * summary, and the chart measure name for the localized placement
     * label).
     */
    @kotlinx.serialization.Serializable
    internal data class ChartListingPayload(
        val title: String,
        val author: String?,
        val detailUrl: String,
        val narrator: String? = null,
        val coverUrl: String? = null,
        val series: List<org.readaloud.app.domain.model.ListingSeries> = emptyList(),
        val summary: String? = null,
        val genres: List<String> = emptyList(),
        val language: String? = null,
        val measure: String? = null,
        val ratingScore: Double? = null,
        val ratingScale: Double? = null,
        val ratingVotes: Int? = null,
    )

    private companion object {
        const val TAG = "ExternalCharts"
        const val TTL_MS = 30 * 60 * 1000L
    }
}

internal fun chartObservationKey(measure: String, listingId: String): String = "$measure:$listingId"
