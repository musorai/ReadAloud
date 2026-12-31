// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.home

import org.junit.Assert.*
import org.junit.Test
import org.readaloud.app.R
import org.readaloud.app.domain.model.*

class HomeProfileShelvesTest {
    private val feed = (1..5).map { Book("id$it", BookSource.LIBRIVOX, "Story $it", "Writer $it") }
    private val older = Book("older", BookSource.LIBRIVOX, "A Long Winter", "Mira Frost")
    private val input = HomeShelfInputs(
        continueItems = emptyList(), newReleases = feed, newReleasesLoading = false, newReleasesError = false,
        pinnedShelves = emptyList(), continueSeries = emptyList(), continueSeriesLoading = false,
        continueSeriesError = false, follows = emptyList(), preferredLanguages = emptyList(),
        finishedKeys = emptySet(), currentBookKey = null, dismissedKeys = emptySet(), hiddenShelves = emptyList(),
        shelfOrder = emptyList(), broaderCatalogue = listOf(older),
    )
    private val bestseller = PopularRanking.Ranked.ChartRanked(
        ExternalListing(
            ExternalProviderId.AUDIBLE, "GB", "B000000099", older.title, older.author, "Another narrator",
            null, "https://example.invalid", null, null,
            AttributedRating("Audible", 4.9, 5.0, 600, RatingScope.RECORDING), "en",
        ),
        PopularRanking.Measure.AUDIBLE_BESTSELLERS, 5,
    )

    private fun picks(
        data: HomeShelfInputs = input,
        profile: DiscoveryProfile = DiscoveryProfile("p"),
        charts: List<PopularRanking.Ranked.ChartRanked> = emptyList(),
        sources: Set<BookSource> = setOf(BookSource.LIBRIVOX),
    ) = buildProfileItems(data, DiscoveryProfiles(listOf(profile)), sources, emptyMap(), emptyList(),
        emptySet(), charts, 1000).getValue("p")

    @Test
    fun lowerChartPositionStillLiftsAnOlderAccessibleMatchWithoutLendingTheRating() {
        val profile = DiscoveryProfile("p", weights = ProfileWeights(popularity = 100))
        val first = picks(profile = profile, charts = listOf(bestseller)).first()
        assertEquals(older, first.book)
        assertNull(first.book?.rating)
        assertEquals(R.string.chart_similar_title, first.reasonLabelRes)
        val unrelated = bestseller.copy(listing = bestseller.listing.copy(author = "Mira Sun"))
        assertFalse(picks(profile = profile, charts = listOf(unrelated)).any { it.reasonLabelRes == R.string.chart_similar_title })
        assertFalse(picks(profile = profile).any { it.reasonLabelRes == R.string.chart_similar_title })
        assertTrue(picks(profile = profile, charts = listOf(bestseller), sources = emptySet()).isEmpty())
    }

    @Test
    fun onlyVerifiedLocalOrLiveServerCopiesEnterMyLibrary() {
        val server = older.copy(id = "server", source = BookSource.ABS_SERVER)
        val data = input.copy(downloads = listOf(feed.first()), broaderCatalogue = listOf(server))
        fun ids(data: HomeShelfInputs) = picks(data, DiscoveryProfile("p", kind = ProfileKind.MY_LIBRARY),
            sources = setOf(BookSource.LIBRIVOX, BookSource.ABS_SERVER)).map { it.book?.id }.toSet()
        assertEquals(setOf("id1"), ids(data))
        assertEquals(setOf("id1", "server"), ids(data.copy(liveServerIds = setOf("server"))))
        assertEquals(emptySet<String>(), ids(data.copy(downloads = emptyList())))
    }

    @Test
    fun preferencePromotesTheAuthorAndSuppressionDoesNotHideTheRawChart() {
        val liked = input.copy(favourites = listOf(DiscoveryFavourite("Another book", older.author)))
        assertEquals(older, picks(liked).first().book)
        assertFalse(picks(liked.copy(dismissedKeys = setOf("rec:LIBRIVOX:older"))).any { it.book == older })
        val profile = DiscoveryProfile("p", kind = ProfileKind.BESTSELLERS, access = ProfileAccess.INCLUDE_EXTERNAL)
        val charts = listOf(bestseller)
        val row = picks(input, profile, charts).single()
        assertTrue(picks(input.copy(dismissedKeys = setOf(row.feedbackKey())), profile, charts).isEmpty())
        assertEquals(5, charts.single().feedPosition)
    }

    @Test
    fun finishedBooksGuideOtherPicksAndPrivateStarsOverrideCompletion() {
        val authors = listOf("Mira Frost", "Nina Lake", "Peter Stone")
        val books = authors.mapIndexed { i, name -> older.copy(id = "n$i", author = name) }
        val finished = books.map { it.copy(id = "old" + it.id, title = "Earlier book") }
        val ratings = mapOf(finished[0].personalRatingKey() to 1, finished[1].personalRatingKey() to 5)
        val results = buildProfileItems(input.copy(newReleases = books, completedBooks = finished,
            broaderCatalogue = emptyList()), DiscoveryProfiles.initial(), setOf(BookSource.LIBRIVOX),
            ratings, emptyList(), emptySet(), emptyList(), 1000).getValue("default-balanced")
        assertEquals(listOf("n1", "n2", "n0"), results.map { it.book?.id })
        assertTrue(results.all { it.book?.rating == null })
    }

    private fun topRatedRow(provider: ExternalProviderId, id: String, score: Double, count: Int?) = bestseller.copy(
        listing = bestseller.listing.copy(provider = provider, listingId = id,
            rating = AttributedRating(provider.displayName, score, 5.0, count,
                if (provider == ExternalProviderId.GOODREADS) RatingScope.WORK else RatingScope.RECORDING)),
        measure = if (provider == ExternalProviderId.AUDIBLE) PopularRanking.Measure.AUDIBLE_TOP_RATED
            else PopularRanking.Measure.RATING,
    )

    @Test
    fun topRatedShelfUsesStableShrinkageInsteadOfMultiplyingByCount() {
        val profile = DiscoveryProfiles.initial().profiles.single { it.kind == ProfileKind.TOP_RATED }.copy(id = "p")
        val charts = listOf(
            topRatedRow(ExternalProviderId.APPLE_BOOKS, "apple", 5.0, 100),
            topRatedRow(ExternalProviderId.APPLE_BOOKS, "few", 5.0, 19),
            topRatedRow(ExternalProviderId.AUDIBLE, "volume", 4.7, 50_000),
            topRatedRow(ExternalProviderId.AUDIBLE, "quality", 4.9, 1_000),
            topRatedRow(ExternalProviderId.AUDIBLE, "filler", 4.4, 100),
            topRatedRow(ExternalProviderId.GOODREADS, "book", 5.0, 10_000),
            topRatedRow(ExternalProviderId.AUDIBLE, "unknown", 5.0, null),
            topRatedRow(ExternalProviderId.AUDIBLE, "zero", 0.0, 100),
        )
        val ranked = picks(input, profile, charts)
        assertEquals(listOf("book", "apple", "quality", "volume", "filler"),
            ranked.map { it.book?.id ?: it.externalListing?.listingId })
        // Re-adding duplicate chart rows or reversing input order cannot change the deterministic shelf order.
        assertEquals(ranked.map { it.feedbackKey() },
            picks(input, profile, charts.reversed() + charts).map { it.feedbackKey() })
        assertTrue(ranked.all { it.providerRank == null })
    }

    @Test
    fun topRatedShelfShrinksTwentyVoteFiveStarsBelowFiveThousandVoteFourPointEight() {
        val profile = DiscoveryProfiles.initial().profiles.single { it.kind == ProfileKind.TOP_RATED }.copy(id = "p")
        val charts = listOf(
            topRatedRow(ExternalProviderId.AUDIBLE, "loud", 5.0, 20),
            topRatedRow(ExternalProviderId.AUDIBLE, "steady", 4.8, 5_000),
        ) + (1..8).map { topRatedRow(ExternalProviderId.AUDIBLE, "fill-$it", 4.4, 100) }
        assertEquals(listOf("steady", "loud"), picks(input, profile, charts).take(2)
            .map { it.externalListing?.listingId })
        val data = input.copy(broaderCatalogue = listOf(older.copy(rating = 5.0, ratingCount = 500)))
        assertEquals("older", picks(data, profile.copy(access = ProfileAccess.ACCESSIBLE_ONLY), charts)
            .single().book?.id)
        val onlyApple = profile.copy(includeCatalogueRatings = false, ratingProviders = setOf(ExternalProviderId.APPLE_BOOKS))
        assertEquals("apple", picks(input, onlyApple, listOf(topRatedRow(ExternalProviderId.APPLE_BOOKS, "apple", 5.0, 100)))
            .single().externalListing?.listingId)
    }
}
