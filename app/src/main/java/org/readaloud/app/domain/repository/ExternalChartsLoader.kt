// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking

/**
 * The provider-published popularity charts behind the Popular lane's
 * external rows (discovery design section 6; capability matrix chart rows).
 * Query-less, storefront-partitioned provider feeds; implementations degrade
 * per provider and never cache a failed fetch. See
 * org.readaloud.app.data.repository.DefaultExternalChartsLoader.
 */
interface ExternalChartsLoader {
    suspend fun load(storefront: String): List<PopularRanking.Ranked.ChartRanked>

    suspend fun loadRatings(provider: ExternalProviderId, storefront: String): List<ExternalListing> = emptyList()

    /** Interest-genre top-rated chart entries (published genres verified, >= vote floor) when supported. */
    suspend fun loadGenreTopRated(genreId: String, storefront: String): List<PopularRanking.Ranked.ChartRanked> = emptyList()

    /**
     * Entries in native provider feed order per measure (never re-sorted by
     * rating or vote count): AUDIBLE_BESTSELLERS is released-only without a
     * vote gate, while AUDIBLE_TOP_RATED and other chart groups apply vote
     * eligibility (`qualifiesForTopRated`) and release filtering.
     * feedPosition retains the original provider position for attribution.
     */
    suspend fun loadNative(storefront: String): List<PopularRanking.Ranked.ChartRanked> = load(storefront)
}
