// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.ExternalChart
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.repository.ExternalChartRepository

/**
 * The scripted chart provider of the deterministic E2E graph: NO network.
 * Records every (storefront) chart request, returns scripted chart rows
 * with published ratings, and can fail once on demand. Registered into the
 * graph's chart-provider SET by FakeRepositoryModule; the REAL loader
 * composes over it, so the E2E lane exercises the production composition.
 */
class ScriptedExternalChartRepository : ExternalChartRepository {

    override val provider: ExternalProviderId = ExternalProviderId.AUDIBLE

    /** Every chart fetch the loader dispatched, in order (storefronts). */
    val requests = mutableListOf<Pair<String, String>>()

    /** Outstanding scripted outages: each charts() call consumes one. A
     *  count (not a one-shot flag) keeps degradation journeys deterministic
     *  even when a pre-test VM-init load consumes the first one. */
    var pendingFailures: Int = 0

    var charts: List<ExternalChart> = emptyList()

    override fun supports(storefront: String): Boolean = storefront in setOf("US", "GB")

    override suspend fun charts(storefront: String): List<ExternalChart> {
        if (pendingFailures > 0) {
            pendingFailures--
            throw org.readaloud.app.domain.model.ExternalCatalogUnavailableException(
                provider, "scripted chart outage",
            )
        }
        for (chart in charts) {
            requests += storefront to chart.measure.name
        }
        return charts.map { chart ->
            chart.copy(listings = chart.listings.map { listing ->
                listing.copy(storefront = storefront)
            })
        }
    }

    var ratings: (ExternalProviderId, String) -> List<ExternalListing> = { _, _ -> emptyList() }

    fun reset() {
        ratings = { _, _ -> emptyList() }
        requests.clear()
        pendingFailures = 0
        charts = emptyList()
    }

    fun seedSampleCharts() {
        charts = defaultCharts()
    }

    private fun defaultCharts(): List<ExternalChart> = listOf(
        ExternalChart(
            measure = PopularRanking.Measure.AUDIBLE_BESTSELLERS,
            listings = listOf(
                ExternalListing(
                    provider = provider,
                    storefront = "US",
                    listingId = "B0BEST001",
                    title = "The Bestseller",
                    author = "Famous Author",
                    narrator = "Known Narrator",
                    coverUrl = null,
                    detailUrl = "https://www.audible.com/pd/B0BEST001",
                    price = null,
                    currency = null,
                    rating = AttributedRating(
                        provider = "Audible", score = 4.7, scale = 5.0,
                        voteCount = 8321, scope = RatingScope.RECORDING,
                    ),
                    language = "en", releaseDate = java.time.LocalDate.of(2020, 1, 1),
                    summary = "A scripted publisher summary of the bestseller.",
                ),
            ),
        ),
        ExternalChart(
            measure = PopularRanking.Measure.AUDIBLE_TOP_RATED,
            listings = listOf(
                ExternalListing(
                    provider = provider, storefront = "US", listingId = "B0EMPTY",
                    title = "Unrated chart entry", author = null, narrator = null, coverUrl = null,
                    detailUrl = "https://www.audible.com/pd/B0EMPTY", price = null, currency = null,
                    rating = AttributedRating("Audible", 0.0, 5.0, 0, RatingScope.RECORDING),
                    language = "en", releaseDate = java.time.LocalDate.of(2020, 1, 1),
                ),
                ExternalListing(
                    provider = provider,
                    storefront = "US",
                    listingId = "B0TOPR001",
                    title = "The Top Rated",
                    author = "Beloved Author",
                    narrator = null,
                    coverUrl = null,
                    detailUrl = "https://www.audible.com/pd/B0TOPR001",
                    price = null,
                    currency = null,
                    rating = AttributedRating(
                        provider = "Audible", score = 4.95, scale = 5.0,
                        voteCount = 214, scope = RatingScope.RECORDING,
                    ),
                    language = "en", releaseDate = java.time.LocalDate.of(2020, 1, 1),
                ),
            ),
        ),
    )
}
