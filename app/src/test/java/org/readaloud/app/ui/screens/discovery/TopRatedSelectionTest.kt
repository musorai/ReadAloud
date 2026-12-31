// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.qualifiesForTopRated

class TopRatedSelectionTest {

    private fun ext(id: String, score: Double?, votes: Int?, rank: Int?, genres: List<String>) = SourceShelfItem.External(
        listing = ExternalListing(
            provider = ExternalProviderId.AUDIBLE,
            storefront = "US",
            listingId = id,
            title = "Title $id",
            author = "Author $id",
            narrator = "Narrator $id",
            coverUrl = null,
            detailUrl = "https://www.audible.com/pd/$id",
            price = null,
            currency = null,
            rating = score?.let { AttributedRating("Audible", it, 5.0, votes, RatingScope.RECORDING) },
            language = "en",
            genres = genres,
        ),
        detailMeasure = PopularRanking.Measure.AUDIBLE_TOP_RATED.name,
        detailRank = rank,
    )

    @Test
    fun comedyFrenchAndSaundersIsExcludedWhenInterestsAreSciFiEvenIfHigherRated() {
        val comedy = ext("french", 4.99, 50_000, 1, listOf("Comedy & Humor", "Arts & Entertainment"))
        val scifiA = ext("scifi-a", 4.75, 2_000, 2, listOf("Science Fiction & Fantasy"))
        val scifiB = ext("scifi-b", 4.85, 1_000, 5, listOf("Science Fiction & Fantasy"))
        val selected = filterAndSortTopRated(listOf(comedy, scifiA, scifiB), setOf("fantasy_scifi"))
        assertEquals(listOf("scifi-b", "scifi-a"), selected.map { it.listingIdOrNull() })
    }

    @Test
    fun audibleTopRatedIsSortedByPublishedRatingNotProviderFeedPosition() {
        val lower = ext("low", 4.55, 500, 1, listOf("Fantasy"))
        val higher = ext("high", 4.9, 3_000, 4, listOf("Fantasy"))
        val unrated = ext("none", null, null, 2, listOf("Fantasy"))
        val selected = filterAndSortTopRated(listOf(lower, unrated, higher), emptySet())
        assertEquals(listOf("high", "low"), selected.map { it.listingIdOrNull() })
        assertTrue(selected.all { (it as SourceShelfItem.External).detailRank == null })
        assertTrue(selected.all { it.rating?.qualifiesForTopRated() == true })
    }

    private fun SourceShelfItem.listingIdOrNull(): String? = when (this) {
        is SourceShelfItem.External -> listing.listingId
        is SourceShelfItem.Connected -> book.id
    }
}
