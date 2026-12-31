// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.ListingSeriesPage
import org.readaloud.app.domain.model.ExternalChart
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ExternalSearchPage

/**
 * One external catalogue adapter (discovery design section 8): provider-scoped,
 * structurally cookie-free, with its own storefront partition and pagination.
 * External providers are separate from [BookSource] — nothing here is playable.
 */
interface ExternalCatalogRepository {

    val provider: ExternalProviderId

    /** Storefronts this provider verified per the P0 capability matrix. */
    fun supports(storefront: String): Boolean

    /** A null page opens the page containing the selected recording. */
    suspend fun series(storefront: String, id: String, page: Int?, origin: String? = null): ListingSeriesPage =
        ListingSeriesPage(emptyList(), 0, false)

    /**
     * One page for the submitted query in [storefront]. Page numbering is the
     * provider's own continuation (Audible `page`, Apple `offset`).
     */
    suspend fun search(query: String, storefront: String, page: Int): ExternalSearchPage
}

/**
 * One external provider's PUBLISHED popularity charts (discovery design
 * section 6; capability matrix chart rows). Separate from
 * [ExternalCatalogRepository]: charts are query-less provider feeds, gated
 * per the same storefront partition, and every measure is a feed-level
 * provider-declared ordering (capability matrix) — an unverified chart is
 * simply not implemented, never simulated.
 */
interface ExternalChartRepository {

    val provider: ExternalProviderId

    /** Storefronts with a verified chart feed per the P0 capability matrix. */
    fun supports(storefront: String): Boolean

    /**
     * The provider's verified charts in [storefront], each carrying its
     * feed-level measure and the provider's own listing order. A failed
     * chart degrades to its absence — the lane never fabricates rows.
     */
    suspend fun charts(storefront: String): List<ExternalChart>
}
