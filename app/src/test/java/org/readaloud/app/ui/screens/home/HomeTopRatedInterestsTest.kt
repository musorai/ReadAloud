// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.*

class HomeTopRatedInterestsTest {

    private fun row(id: String, score: Double, votes: Int, pos: Int, genres: List<String>) =
        PopularRanking.Ranked.ChartRanked(
            listing = ExternalListing(
                ExternalProviderId.AUDIBLE, "US", id, "Book $id", "Author $id", "Narrator",
                null, "https://www.audible.com/pd/$id", null, null,
                AttributedRating("Audible", score, 5.0, votes, RatingScope.RECORDING), "en",
                genres = genres,
            ),
            PopularRanking.Measure.AUDIBLE_TOP_RATED, pos,
        )

    @Test
    fun homeTopRatedFollowsSelectedInterestsAndSortsByRating() {
        val profile = DiscoveryProfile(
            id = "test-top-rated",
            kind = ProfileKind.TOP_RATED,
            access = ProfileAccess.INCLUDE_EXTERNAL,
        )
        val input = HomeShelfInputs(
            continueItems = emptyList(), newReleases = emptyList(), newReleasesLoading = false, newReleasesError = false,
            pinnedShelves = emptyList(), continueSeries = emptyList(), continueSeriesLoading = false,
            continueSeriesError = false, follows = emptyList(), preferredLanguages = emptyList(),
            finishedKeys = emptySet(), currentBookKey = null, dismissedKeys = emptySet(), hiddenShelves = emptyList(),
            shelfOrder = emptyList(), broaderCatalogue = emptyList(),
            interestGenres = setOf("fantasy_scifi"),
        )
        val charts = listOf(
            row("comedy-1", 4.95, 10_000, 0, listOf("Comedy & Humor")),
            row("sf-low", 4.6, 2_000, 1, listOf("Science Fiction & Fantasy")),
            row("sf-high", 4.88, 5_000, 7, listOf("Science Fiction", "Fantasy")),
        )
        val items = buildProfileItems(
            input, DiscoveryProfiles(listOf(profile)), setOf(BookSource.LIBRIVOX), emptyMap(), emptyList(),
            emptySet(), charts, 100_000,
        ).getValue(profile.id)
        assertEquals(listOf("sf-high", "sf-low"), items.map { it.externalListing?.listingId })
        assertTrue(items.all { it.externalListing?.rating?.isPublished() == true })
    }
}
