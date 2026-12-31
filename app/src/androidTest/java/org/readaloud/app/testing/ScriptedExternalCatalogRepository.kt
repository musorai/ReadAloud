// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import kotlinx.coroutines.CompletableDeferred
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ExternalSearchPage
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.repository.ExternalCatalogRepository

/**
 * The scripted external provider of the deterministic E2E graph (discovery
 * design section 3/8): NO network. It records every (query, storefront)
 * request for absence assertions (privacy journeys), returns scripted
 * listings, and can fail once on demand. Registered into the graph's
 * external-provider SET by FakeRepositoryModule.
 */
class ScriptedExternalCatalogRepository : ExternalCatalogRepository {

    override val provider: ExternalProviderId = ExternalProviderId.AUDIBLE

    /** Every search the orchestrator dispatched, in order. */
    val requests = mutableListOf<Pair<String, String>>()

    /** When set, the NEXT search throws (partial-failure journeys). */
    var failNext: Boolean = false

    /** Test-released gate: search suspends until released (delayed offers). */
    var gate: CompletableDeferred<Unit>? = null

    var listings: List<ExternalListing> = defaultListings()

    override fun supports(storefront: String): Boolean = storefront in setOf("US", "GB")

    override suspend fun search(query: String, storefront: String, page: Int): ExternalSearchPage {
        requests.add(query to storefront)
        gate?.await()
        if (failNext) {
            failNext = false
            throw org.readaloud.app.domain.model.ExternalCatalogUnavailableException(
                provider, "scripted outage",
            )
        }
        return ExternalSearchPage(listings = listings, hasMore = false)
    }

    override suspend fun series(storefront: String, id: String, page: Int?, origin: String?) =
        org.readaloud.app.domain.model.ListingSeriesPage(listings.filter { row -> row.series.any { it.id == id } }
            .map { it.copy(storefront = storefront) }, 0, false)

    fun reset() {
        requests.clear()
        failNext = false
        gate = null
        listings = defaultListings()
    }

    private fun defaultListings(): List<ExternalListing> = listOf(
        ExternalListing(
            provider = provider,
            storefront = "US",
            listingId = "B000DUNE",
            title = "Dune",
            author = "Frank Herbert",
            narrator = "Scott Brick",
            coverUrl = null,
            detailUrl = "https://www.audible.com/pd/B000DUNE",
            price = 25.99,
            currency = "USD",
            rating = AttributedRating(
                provider = "Audible", score = 4.6, scale = 5.0,
                voteCount = 127399, scope = RatingScope.RECORDING, dimension = "overall",
            ),
            language = null,
        ),
    )
}
