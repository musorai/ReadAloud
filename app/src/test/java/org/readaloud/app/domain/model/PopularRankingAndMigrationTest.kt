package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Popular across services ranking (design section 6) and the idempotent
 * Popular shelf migration (design section 1).
 */
class PopularRankingAndMigrationTest {

    private fun book(
        id: String,
        listeners: Long? = null,
        rating: Double? = null,
        ratingCount: Int? = null,
    ) = Book(
        id = id, source = BookSource.LIBRIVOX, title = "Book $id", author = "A",
        rating = rating, ratingCount = ratingCount, listenersCount = listeners,
    )

    // --- PopularRanking ---

    @Test
    fun listenerCountsPlaceAboveRatingsAboveUnproved() {
        val ranked = PopularRanking.rank(
            listOf(
                book("unrated"),
                book("rated", rating = 4.9, ratingCount = 300),
                book("listened", listeners = 914_000),
                book("subthreshold", rating = 5.0, ratingCount = 3),
            ),
        )
        // Equal-placement ties break by title: "Book subthreshold" before
        // "Book unrated". Both carry NO published proof (a rating below the
        // vote threshold is not proof).
        assertEquals(
            listOf("listened", "rated", "subthreshold", "unrated"),
            ranked.map { (it as PopularRanking.Ranked.BookRanked).book.id },
        )
        assertEquals(PopularRanking.Measure.LISTENERS, ranked[0].measure)
        assertEquals(PopularRanking.Measure.RATING, ranked[1].measure)
        assertNull(ranked[2].measure)
        assertNull(ranked[3].measure)
    }

    @Test
    fun theTwentyVoteBoundaryIsExact() {
        val atThreshold = PopularRanking.rank(listOf(book("at", rating = 4.5, ratingCount = 20)))
        val belowThreshold = PopularRanking.rank(listOf(book("below", rating = 4.5, ratingCount = 19)))
        assertEquals(PopularRanking.Measure.RATING, atThreshold.single().measure)
        assertNull(belowThreshold.single().measure)
    }

    @Test
    fun publishedValuesStayAsPublished() {
        val ranked = PopularRanking.rank(listOf(book("x", listeners = 914_000)))
        assertEquals(914_000.0, ranked.single().publishedValue!!, 1e-9)
    }

    @Test
    fun orderingIsStableForEqualInputs() {
        val input = listOf(book("a", listeners = 100), book("b", listeners = 100))
        val first = PopularRanking.rank(input).map { (it as PopularRanking.Ranked.BookRanked).book.id }
        val second = PopularRanking.rank(input).map { (it as PopularRanking.Ranked.BookRanked).book.id }
        assertEquals(first, second)
    }

    // --- Chart rows (English popularity, capability matrix AUDIBLE rows) ---

    private fun chartRow(
        id: String,
        measure: PopularRanking.Measure,
        feedPosition: Int,
    ) = PopularRanking.Ranked.ChartRanked(
        listing = ExternalListing(
            provider = ExternalProviderId.AUDIBLE,
            storefront = "US",
            listingId = id,
            title = "Chart $id",
            author = null,
            narrator = null,
            coverUrl = null,
            detailUrl = "https://www.audible.com/pd/$id",
            price = null,
            currency = null,
            rating = null,
            language = "en",
        ),
        measure = measure,
        feedPosition = feedPosition,
    )

    @Test
    fun chartRowsPlaceAboveUnprovedAndBelowConcreteMeasures() {
        val litresBook = Book(
            id = "litresFeed", source = BookSource.LITRES,
            title = "Book litresFeed", author = "A",
        )
        val ranked = PopularRanking.rank(
            listOf(
                book("unproved"),
                book("listened", listeners = 900),
                book("rated", rating = 4.2, ratingCount = 500),
                litresBook,
            ),
            chartEntries = listOf(
                chartRow("best1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0),
                chartRow("best2", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 1),
                chartRow("top1", PopularRanking.Measure.AUDIBLE_TOP_RATED, 2),
            ),
        )
        // Concrete published values first (listeners 900 > rating 4.2), then
        // the feed-level tier: the provider's own order (positions 0,1,2),
        // then the Litres popularity feed book (no position), unproved last.
        val titles = ranked.map { it.displayTitle() }
        assertEquals(
            listOf(
                "Book listened",
                "Book rated",
                "Chart best1",
                "Chart best2",
                "Chart top1",
                "Book litresFeed",
                "Book unproved",
            ),
            titles,
        )
    }

    @Test
    fun chartRowsKeepTheProviderOrderWithinTheFeedTier() {
        val ranked = PopularRanking.rank(
            emptyList(),
            chartEntries = listOf(
                chartRow("c3", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 2),
                chartRow("c1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0),
                chartRow("c2", PopularRanking.Measure.AUDIBLE_TOP_RATED, 1),
            ),
        )
        assertEquals(listOf("Chart c1", "Chart c2", "Chart c3"), ranked.map { it.displayTitle() })
        assertTrue(ranked.all { it is PopularRanking.Ranked.ChartRanked })
        assertEquals(PopularRanking.Measure.AUDIBLE_BESTSELLERS, ranked[0].measure)
        // c2 is the top-rated chart row at feed position 1.
        assertEquals(PopularRanking.Measure.AUDIBLE_TOP_RATED, ranked[1].measure)
        assertEquals(PopularRanking.Measure.AUDIBLE_BESTSELLERS, ranked[2].measure)
    }

    @Test
    fun chartPlacementStaysFeedLevelEvenWithHighRatings() {
        // A top-rated row carries a published rating on its listing; the
        // PLACEMENT stays feed-level (the provider's order), never rescored.
        val ratedRow = PopularRanking.Ranked.ChartRanked(
            listing = ExternalListing(
                provider = ExternalProviderId.AUDIBLE,
                storefront = "US",
                listingId = "t1",
                title = "Chart t1",
                author = null,
                narrator = null,
                coverUrl = null,
                detailUrl = "https://www.audible.com/pd/t1",
                price = null,
                currency = null,
                rating = AttributedRating(
                    provider = "Audible", score = 4.95, scale = 5.0,
                    voteCount = 42, scope = RatingScope.RECORDING,
                ),
                language = "en",
            ),
            measure = PopularRanking.Measure.AUDIBLE_TOP_RATED,
            feedPosition = 0,
        )
        val ranked = PopularRanking.rank(
            listOf(book("rated", rating = 3.9, ratingCount = 9000)),
            chartEntries = listOf(ratedRow),
        )
        // The 3.9 concrete rating outranks the feed-level chart tier even
        // though the chart row's own rating is higher — no blending.
        assertEquals("Book rated", ranked[0].displayTitle())
        assertEquals("Chart t1", ranked[1].displayTitle())
    }

    // --- PopularShelfMigration ---

    @Test
    fun migrationLeavesAnEmptyOrderEmpty() {
        assertEquals(emptyList<String>(), PopularShelfMigration.apply(emptyList()))
    }

    @Test
    fun migrationInsertsPopularAfterRecommended() {
        assertEquals(
            listOf("CONTINUE_LISTENING", "RECOMMENDED", "POPULAR", "RECENTLY_AVAILABLE"),
            PopularShelfMigration.apply(
                listOf("CONTINUE_LISTENING", "RECOMMENDED", "RECENTLY_AVAILABLE"),
            ),
        )
    }

    @Test
    fun migrationAppendsWhenRecommendedIsAbsent() {
        assertEquals(
            listOf("CONTINUE_LISTENING", "RECENTLY_AVAILABLE", "POPULAR"),
            PopularShelfMigration.apply(listOf("CONTINUE_LISTENING", "RECENTLY_AVAILABLE")),
        )
    }

    @Test
    fun migrationIsIdempotent() {
        val once = PopularShelfMigration.apply(listOf("RECOMMENDED", "RECENTLY_AVAILABLE"))
        val twice = PopularShelfMigration.apply(once)
        assertEquals(once, twice)
        assertTrue("POPULAR" in twice)
    }
}
