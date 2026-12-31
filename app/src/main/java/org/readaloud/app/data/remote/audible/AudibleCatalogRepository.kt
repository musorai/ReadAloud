// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.audible

import javax.inject.Inject
import javax.inject.Singleton
import org.readaloud.app.domain.model.ExternalCatalogUnavailableException
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ListingSeriesPage
import org.readaloud.app.domain.model.ExternalSearchPage
import org.readaloud.app.domain.repository.ExternalCatalogRepository

/**
 * The Audible external catalogue adapter (capability matrix AUDIBLE rows).
 * Listings and attributed ratings are verified; genre browse is NOT (stays
 * disabled). The adapter never simulates playback access: every listing is
 * `Preview`-at-best — audio is DRM-protected end to end, so the only in-app
 * action is the verified link-out (and a sample via the app's preview path in
 * the book view). Chart rows live in [AudibleChartRepository].
 */
@Singleton
class AudibleCatalogRepository @Inject constructor(
    private val api: AudibleApi,
) : ExternalCatalogRepository {

    override val provider: ExternalProviderId = ExternalProviderId.AUDIBLE

    override fun supports(storefront: String): Boolean =
        storefront in SUPPORTED_STOREFRONTS

    override suspend fun series(storefront: String, id: String, page: Int?, origin: String?): ListingSeriesPage {
        require(supports(storefront))
        val (products, index, more) = api.seriesPage(storefront, id, page, origin)
        return ListingSeriesPage(products.mapNotNull { AudibleListingMapper.toListing(it, provider, storefront) }, index, more)
    }

    override suspend fun search(
        query: String,
        storefront: String,
        page: Int,
    ): ExternalSearchPage {
        if (!supports(storefront)) {
            throw ExternalCatalogUnavailableException(
                provider,
                "Audible has no verified $storefront storefront (capability matrix)",
            )
        }
        val response = try {
            api.search(query, storefront, page, PAGE_SIZE)
        } catch (e: AudibleApi.AudibleCatalogHttpException) {
            throw ExternalCatalogUnavailableException(provider, "Audible catalog HTTP ${e.code}", e)
        } catch (e: Exception) {
            // Decode failures and IO errors degrade to the unavailability
            // ladder — never a crash, never a fabricated page.
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw ExternalCatalogUnavailableException(provider, "Audible catalog failed: ${e.message}", e)
        }

        val listings = response.products.mapNotNull { AudibleListingMapper.toListing(it, provider, storefront) }
        val hasMore = response.totalResults?.let { total ->
            (page + 1) * PAGE_SIZE < total
        } ?: false
        return ExternalSearchPage(listings = listings, hasMore = hasMore)
    }

    private companion object {
        val SUPPORTED_STOREFRONTS = setOf("US", "GB")
        const val PAGE_SIZE = 10
    }
}
