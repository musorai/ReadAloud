// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.audible

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import org.readaloud.app.data.remote.audible.dto.AudibleProductDto
import org.readaloud.app.domain.model.ExternalCatalogUnavailableException
import org.readaloud.app.domain.model.ExternalChart
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.repository.ExternalChartRepository
import org.readaloud.app.util.catching

/**
 * The Audible chart adapter (capability matrix AUDIBLE chart rows, verified
 * live 2026-12-14): the SAME anonymous catalog endpoint as the search
 * adapter, queried without keywords with the provider's own chart sorts.
 * `BestSellers` is the bestseller-sorted listing, `AvgRating` the top-rated
 * listing; both return 200 anonymously on api.audible.{com,co.uk} with the
 * app's response groups and keep a stable order across repeated runs.
 * Each fetch requests ONE bounded page per chart via `num_results` (50 for
 * BestSellers, 25 for AvgRating) and sends no `page` parameter. Each chart is
 * FEED-LEVEL (the provider's order is the published signal); per-chart failures
 * degrade to that chart's absence — never a fabricated row, never a crash.
 * The loader preserves native feed order and applies the release and rating
 * rules per measure while keeping the original position for detail.
 */
@Singleton
class AudibleChartRepository @Inject constructor(
    private val api: AudibleApi,
) : ExternalChartRepository {

    override val provider: ExternalProviderId = ExternalProviderId.AUDIBLE

    override fun supports(storefront: String): Boolean =
        storefront in SUPPORTED_STOREFRONTS

    override suspend fun charts(storefront: String): List<ExternalChart> {
        if (!supports(storefront)) {
            throw ExternalCatalogUnavailableException(
                provider,
                "Audible has no verified $storefront chart storefront (capability matrix)",
            )
        }
        // One fetch per chart; a failed chart vanishes, the other still lands.
        val bestsellers = fetchChart(storefront, SORT_BESTSELLERS, PopularRanking.Measure.AUDIBLE_BESTSELLERS)
        val topRated = fetchChart(storefront, SORT_AVG_RATING, PopularRanking.Measure.AUDIBLE_TOP_RATED)
        return listOfNotNull(bestsellers, topRated).filter { it.listings.isNotEmpty() }
    }

    /** Category-scoped Audible AvgRating browse carrying published category ladders and ratings. */
    suspend fun genreTopRated(storefront: String, categoryId: String, size: Int = 50): List<org.readaloud.app.domain.model.ExternalListing> {
        val response = api.chart(storefront, SORT_AVG_RATING, size, categoryId = categoryId)
        return response.products.mapNotNull { AudibleListingMapper.toListing(it, provider, storefront) }
    }

    private suspend fun fetchChart(
        storefront: String,
        sortBy: String,
        measure: PopularRanking.Measure,
    ): ExternalChart? = try {
        // The bestseller feed includes preorders. Fill from a larger single
        // page without additional requests or relaxing the eligibility rules.
        val size = if (sortBy == SORT_BESTSELLERS) 50 else 25
        val response = api.chart(storefront, sortBy, size)
        val listings = response.products
            .mapNotNull { product: AudibleProductDto ->
                AudibleListingMapper.toListing(product, provider, storefront)
            }
        val positions = mutableMapOf<String, Int>()
        response.products.forEachIndexed { index, product -> positions.putIfAbsent(product.asin, index) }
        ExternalChart(measure = measure, listings = listings, sourcePositions = positions)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // HTTP errors, decode failures, IO: the chart degrades to absence.
        // Logged for diagnosis; never surfaced as a fabricated empty success.
        // catching keeps android.util.Log JVM-test-safe (not mocked; the
        // UnifiedDiscoveryRepository precedent).
        catching {
            android.util.Log.w(TAG, "Audible $sortBy chart unavailable: ${e.message}")
        }
        null
    }

    private companion object {
        const val TAG = "AudibleCharts"
        val SUPPORTED_STOREFRONTS = setOf("US", "GB")
        const val SORT_BESTSELLERS = "BestSellers"
        const val SORT_AVG_RATING = "AvgRating"
    }
}
