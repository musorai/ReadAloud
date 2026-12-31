// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.ExternalChart
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.repository.ExternalChartRepository

/**
 * The Popular lane's chart composition (capability matrix chart rows):
 * deterministic provider order, cross-chart dedup, per-provider failure
 * isolation, and the no-negative-cache rule — a failed fetch is retried,
 * never cached as an empty success.
 */
class ExternalChartsLoaderTest {

    private class MutableClock(var now: Long = 0L) : org.readaloud.app.util.DiscoveryClock {
        override fun nowEpochMs(): Long = now
    }

    private class ScriptedCharts(
        override val provider: ExternalProviderId,
        private val supported: Set<String>,
    ) : ExternalChartRepository {
        var chartsByStorefront: MutableMap<String, List<ExternalChart>> = mutableMapOf()
        var requestCount = 0
        var failNext: Boolean = false

        override fun supports(storefront: String): Boolean = storefront in supported

        override suspend fun charts(storefront: String): List<ExternalChart> {
            requestCount++
            if (failNext) {
                failNext = false
                throw IllegalStateException("scripted outage")
            }
            return chartsByStorefront[storefront].orEmpty()
        }
    }

    private fun listing(id: String, title: String) = ExternalListing(
        provider = ExternalProviderId.AUDIBLE,
        storefront = "US",
        listingId = id,
        title = title,
        author = "Author",
        narrator = null,
        coverUrl = null,
        detailUrl = "https://www.audible.com/pd/$id",
        price = null,
        currency = null,
        rating = AttributedRating(
            provider = "Audible", score = 4.5, scale = 5.0,
            voteCount = 120, scope = RatingScope.RECORDING,
        ),
        language = "en", releaseDate = java.time.LocalDate.of(1969, 12, 31),
    )

    private val us = setOf("US")

    private class RecordingObservations : org.readaloud.app.domain.repository.ProviderObservationRepository {
        val rows = mutableListOf<Pair<String, String>>() // kind to entityId
        override suspend fun put(
            providerId: String, market: String, kind: org.readaloud.app.domain.repository.ObservationKind,
            entityId: String, payloadJson: String, matcherVersion: String?, ttlMs: Long?,
        ) {
            rows += kind.name to entityId
        }
        override suspend fun fresh(
            providerId: String, market: String, kind: org.readaloud.app.domain.repository.ObservationKind, entityId: String,
        ) = null
        override suspend fun freshPartition(
            providerId: String, market: String, kind: org.readaloud.app.domain.repository.ObservationKind,
        ) = emptyList<org.readaloud.app.domain.repository.ProviderObservation>()
        override suspend fun purgeExpired(currentMatcherVersion: String) = Unit
    }

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    @Test
    fun composesInProviderOrderWithFeedPositionsAndDedup() = runBlocking {
        val audible = ScriptedCharts(ExternalProviderId.AUDIBLE, us)
        audible.chartsByStorefront["US"] = listOf(
            ExternalChart(
                PopularRanking.Measure.AUDIBLE_BESTSELLERS,
                listOf(listing("a1", "Bestseller"), listing("a2", "Second")),
            ),
            ExternalChart(
                PopularRanking.Measure.AUDIBLE_TOP_RATED,
                // a1 repeats across charts: the bestseller occurrence wins.
                listOf(listing("a1", "Bestseller"), listing("a3", "Top rated")),
            ),
        )
        val clock = MutableClock()
        val observations = RecordingObservations()
        val loader = DefaultExternalChartsLoader(setOf(audible), clock, observations, json)

        val native = loader.loadNative("US")
        assertEquals(listOf("a1", "a2", "a1", "a3"), native.map { it.listing.listingId })
        assertEquals(listOf(0, 1, 0, 1), native.map { it.feedPosition })

        val entries = loader.load("US")

        assertEquals(listOf("Bestseller", "Second", "Top rated"), entries.map { it.listing.title })
        assertEquals(listOf(0, 1, 2), entries.map { it.feedPosition })
        assertEquals(
            PopularRanking.Measure.AUDIBLE_BESTSELLERS,
            entries.first { it.listing.listingId == "a1" }.measure,
        )
        // Keep per-measure evidence for navigation and a backward-compatible listing key.
        assertEquals(
            listOf("CHART:AUDIBLE_BESTSELLERS:a1", "CHART:AUDIBLE_BESTSELLERS:a2",
                "CHART:AUDIBLE_TOP_RATED:a1", "CHART:AUDIBLE_TOP_RATED:a3", "CHART:a1", "CHART:a2", "CHART:a3"),
            observations.rows.map { "${it.first}:${it.second}" },
        )
    }

    @Test
    fun topRatedOmitsMissingAndZeroVoteScoresWithoutRenumberingTheNativeChart() = runBlocking {
        val audible = ScriptedCharts(ExternalProviderId.AUDIBLE, us)
        val rated = listing("rated", "Rated")
        val missing = listing("missing", "Missing").copy(rating = null)
        val unrated = listing("unrated", "Unrated").copy(rating = rated.rating!!.copy(score = 0.0, voteCount = 0))
        audible.chartsByStorefront["US"] = listOf(
            ExternalChart(PopularRanking.Measure.AUDIBLE_BESTSELLERS, listOf(unrated, rated)),
            ExternalChart(PopularRanking.Measure.AUDIBLE_TOP_RATED, listOf(missing, unrated, rated)),
        )
        val rows = DefaultExternalChartsLoader(setOf(audible), MutableClock(), RecordingObservations(), json)
            .loadNative("US")
        // BestSellers keeps the unrated released row at position 0; Top rated omits missing/unrated.
        assertEquals(listOf("unrated", "rated", "rated"), rows.map { it.listing.listingId })
        assertEquals(listOf(0, 1, 2), rows.map { it.feedPosition })
    }

    @Test
    fun bestsellersKeepNativeProviderOrderAndOnlyRequireReleaseWithoutAVoteGate() = runBlocking {
        val repo = ScriptedCharts(ExternalProviderId.AUDIBLE, us)
        val today = java.time.LocalDate.of(2026, 12, 20)
        fun entry(id: String, votes: Int?, score: Double = 5.0) = listing(id, id).copy(
            releaseDate = today, rating = AttributedRating("Audible", score, 5.0, votes, RatingScope.RECORDING),
        )
        repo.chartsByStorefront["US"] = listOf(ExternalChart(PopularRanking.Measure.AUDIBLE_BESTSELLERS,
            listOf(entry("preorder", 20000).copy(releaseDate = today.plusDays(1)),
                entry("unknownDate", 30000).copy(releaseDate = null),
                entry("unrated", null).copy(rating = null), entry("few", 19), entry("unknown", null),
                entry("lower", 100, 4.8), entry("large", 10000, 4.9), entry("minimum", 20))))
        val instant = today.atStartOfDay(java.time.ZoneId.of("America/Los_Angeles")).toInstant()
        val clock = MutableClock(instant.toEpochMilli() - 1)
        val loader = DefaultExternalChartsLoader(setOf(repo), clock, RecordingObservations(), json)
        assertTrue(loader.loadNative("US").isEmpty())
        clock.now++
        val rows = loader.loadNative("US")
        assertEquals(listOf("unrated", "few", "unknown", "lower", "large", "minimum"), rows.map { it.listing.listingId })
        assertEquals(listOf(2, 3, 4, 5, 6, 7), rows.map { it.feedPosition })
    }

    @Test
    fun topRatedKeepsProviderFeedOrderInsteadOfResortingByScoreOrVotes() = runBlocking {
        val repo = ScriptedCharts(ExternalProviderId.AUDIBLE, us)
        val today = java.time.LocalDate.of(2026, 12, 20)
        fun entry(id: String, score: Double, votes: Int, release: java.time.LocalDate = today) = listing(id, id).copy(
            releaseDate = release, rating = AttributedRating("Audible", score, 5.0, votes, RatingScope.RECORDING),
        )
        repo.chartsByStorefront["US"] = listOf(ExternalChart(PopularRanking.Measure.AUDIBLE_TOP_RATED,
            listOf(entry("first", 4.9, 30), entry("second", 4.7, 50_000), entry("low", 4.6, 25),
                entry("few", 5.0, 19), entry("preorder", 5.0, 500, today.plusDays(1))),
            sourcePositions = mapOf("second" to 9)))
        val instant = today.atStartOfDay(java.time.ZoneId.of("America/Los_Angeles")).toInstant().toEpochMilli()
        val rows = DefaultExternalChartsLoader(setOf(repo), MutableClock(instant), RecordingObservations(), json)
            .loadNative("US")
        assertEquals(listOf("first", "second", "low"), rows.map { it.listing.listingId })
        assertEquals(listOf(0, 9, 2), rows.map { it.feedPosition })
    }

    @Test
    fun providerFailureIsolates() = runBlocking {
        val audible = ScriptedCharts(ExternalProviderId.AUDIBLE, us)
        audible.chartsByStorefront["US"] = listOf(
            ExternalChart(PopularRanking.Measure.AUDIBLE_BESTSELLERS, listOf(listing("a1", "A"))),
        )
        val other = ScriptedCharts(ExternalProviderId.APPLE_BOOKS, us)
        other.chartsByStorefront["US"] = listOf(
            ExternalChart(PopularRanking.Measure.AUDIBLE_BESTSELLERS, listOf(listing("b1", "B"))),
        )
        other.failNext = true
        val loader = DefaultExternalChartsLoader(setOf(audible, other), MutableClock(), RecordingObservations(), json)

        val entries = loader.load("US")

        assertEquals(listOf("A"), entries.map { it.listing.title })
    }

    @Test
    fun failedCompositionIsNeverCached() = runBlocking {
        val audible = ScriptedCharts(ExternalProviderId.AUDIBLE, us)
        val loader = DefaultExternalChartsLoader(setOf(audible), MutableClock(), RecordingObservations(), json)

        // First load: outage -> empty, NOT cached.
        audible.failNext = true
        assertTrue(loader.load("US").isEmpty())
        assertEquals(1, audible.requestCount)

        // Second load: retries (a failure is never a cached negative).
        audible.chartsByStorefront["US"] = listOf(
            ExternalChart(PopularRanking.Measure.AUDIBLE_BESTSELLERS, listOf(listing("a1", "A"))),
        )
        val entries = loader.load("US")
        assertEquals(2, audible.requestCount)
        assertEquals(listOf("A"), entries.map { it.listing.title })

        // Third load within the TTL: the NON-EMPTY composition is cached.
        loader.load("US")
        assertEquals(2, audible.requestCount)
    }

    @Test
    fun ttlExpiryRefetches() = runBlocking {
        val audible = ScriptedCharts(ExternalProviderId.AUDIBLE, us)
        audible.chartsByStorefront["US"] = listOf(
            ExternalChart(PopularRanking.Measure.AUDIBLE_BESTSELLERS, listOf(listing("a1", "A"))),
        )
        val clock = MutableClock()
        val loader = DefaultExternalChartsLoader(setOf(audible), clock, RecordingObservations(), json)
        loader.load("US")
        loader.load("US")
        assertEquals(1, audible.requestCount)

        clock.now = DefaultExternalChartsLoader_TTL + 1
        loader.load("US")
        assertEquals(2, audible.requestCount)
    }

    @Test
    fun unsupportedStorefrontQueriesNothing() = runBlocking {
        val audible = ScriptedCharts(ExternalProviderId.AUDIBLE, us)
        val loader = DefaultExternalChartsLoader(setOf(audible), MutableClock(), RecordingObservations(), json)

        val entries = loader.load("RU")

        assertTrue(entries.isEmpty())
        assertEquals(0, audible.requestCount)
    }

    private companion object {
        const val DefaultExternalChartsLoader_TTL = 30 * 60 * 1000L
    }
}
