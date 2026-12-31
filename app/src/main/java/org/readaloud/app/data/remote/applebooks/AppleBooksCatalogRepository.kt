// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.applebooks

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import org.readaloud.app.data.remote.applebooks.dto.AppleAudiobookDto
import org.readaloud.app.domain.model.ExternalCatalogUnavailableException
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ExternalSearchPage
import org.readaloud.app.domain.repository.ExternalCatalogRepository

/**
 * The Apple Books external catalogue adapter (capability matrix APPLE BOOKS
 * rows). Listing search with price/currency and verified `books.apple.com`
 * link-outs is verified live; ratings and charts are not published by this
 * API and stay null — never invented.
 */
@Singleton
class AppleBooksCatalogRepository @Inject constructor(
    private val api: AppleBooksApi,
) : ExternalCatalogRepository {

    override val provider: ExternalProviderId = ExternalProviderId.APPLE_BOOKS

    override fun supports(storefront: String): Boolean =
        storefront in SUPPORTED_STOREFRONTS

    override suspend fun search(
        query: String,
        storefront: String,
        page: Int,
    ): ExternalSearchPage {
        if (!supports(storefront)) {
            throw ExternalCatalogUnavailableException(
                provider,
                "Apple Books has no verified $storefront audiobook storefront (RU verified empty)",
            )
        }
        val response = try {
            api.search(query, storefront, page, PAGE_SIZE)
        } catch (e: AppleBooksApi.AppleBooksHttpException) {
            throw ExternalCatalogUnavailableException(provider, "Apple Books HTTP ${e.code}", e)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw ExternalCatalogUnavailableException(provider, "Apple Books failed: ${e.message}", e)
        }

        val listings = response.results.mapNotNull { it.toListing(storefront) }
        // The API publishes no total: the documented continuation heuristic is
        // "a full page means more may exist". fullPage stays the page's own
        // verdict (a partial page is the honest end).
        val hasMore = listings.size == PAGE_SIZE
        return ExternalSearchPage(listings = listings, hasMore = hasMore)
    }

    private fun AppleAudiobookDto.toListing(storefront: String): ExternalListing? {
        val listingId = collectionId.toString()
        if (listingId == "0") return null
        val title = collectionName?.trim().orEmpty()
        if (title.isEmpty()) return null
        val detailUrl = collectionViewUrl?.takeIf { url ->
            url.startsWith("https://books.apple.com/")
        } ?: return null // no verified link-out -> no listing (never a guessed URL)
        val price = collectionPrice?.takeIf { it >= 0.0 }
        return ExternalListing(
            provider = provider,
            storefront = storefront,
            listingId = listingId,
            title = title,
            author = artistName?.trim()?.takeIf { it.isNotEmpty() },
            narrator = null, // not published on search cards; honestly unavailable
            coverUrl = artworkUrl100?.takeIf { it.startsWith("https://") },
            detailUrl = detailUrl,
            price = price,
            currency = currency?.trim()?.takeIf { it.isNotEmpty() },
            rating = null, // no ratings in this API (capability matrix)
            language = null, // not published per listing; unknown stays unknown
            genres = listOfNotNull(primaryGenreName?.trim()?.takeIf { it.isNotEmpty() }),
        )
    }

    private companion object {
        val SUPPORTED_STOREFRONTS = setOf("US", "GB")
        const val PAGE_SIZE = 25
    }
}
