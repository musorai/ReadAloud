// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Verified external catalogue listings (discovery design sections 3/5) — the
 * result of a submitted search or a fixed public list on a non-playable
 * provider. Never a [Book]: external providers carry
 * no playback identity and never join the playable catalogue.
 */
data class ExternalListing(
    val provider: ExternalProviderId,
    /** Marketplace code the listing was checked in ("US", "GB", or "GLOBAL" for Goodreads). */
    val storefront: String,
    /** Provider listing id (Audible ASIN, Apple collectionId or Goodreads book ID). */
    val listingId: String,
    val title: String,
    val author: String?,
    /** Null when the provider does not expose narrator data (Apple: unavailable). */
    val narrator: String?,
    val coverUrl: String?,
    /** Verified HTTPS link-out for this listing in this storefront. */
    val detailUrl: String,
    val price: Double?,
    val currency: String?,
    /** Published rating when the provider exposes one (including public rating lists). */
    val rating: AttributedRating?,
    /** Published language string when present; null is unknown, never guessed. */
    val language: String?,
    /** The provider's own short merchandising summary; null when absent. */
    val summary: String? = null,
    val series: List<ListingSeries> = emptyList(),
    /** Storefront release date for this recording, when supplied. */
    val releaseDate: java.time.LocalDate? = null,
    /** Published provider genre/category labels when supplied (never guessed). */
    val genres: List<String> = emptyList(),
)

data class ListingSeriesPage(val listings: List<ExternalListing>, val page: Int, val hasMore: Boolean)

@kotlinx.serialization.Serializable
data class ListingSeries(val id: String, val name: String, val position: String? = null)

/**
 * One raw source page of external listings. [hasMore] is the provider's own
 * continuation verdict: Audible's `page` + `total_results` are verified, and
 * Apple's `offset` + page-size continuation is the documented API behaviour.
 * It is never derived from `listings.size >= pageSize` alone for Audible.
 */
data class ExternalSearchPage(
    val listings: List<ExternalListing>,
    val hasMore: Boolean,
)

/** A verified external listing lookup failed without crashing other providers. */
class ExternalCatalogUnavailableException(
    val provider: ExternalProviderId,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * One provider-published popularity chart (capability matrix: verified chart
 * rows only — Audible `BestSellers`/`AvgRating` sorts verified 2026-12-14;
 * separate from the Apple Books ratings list). The listing order is the provider's own
 * published ranking; the [measure] is feed-level, never a per-title score.
 * A chart request carries NO user query — nothing to send, nothing to retain.
 */
data class ExternalChart(
    val measure: PopularRanking.Measure,
    val listings: List<ExternalListing>,
    /** Zero-based original offsets, including gaps left by unmappable products. */
    val sourcePositions: Map<String, Int> = emptyMap(),
)
