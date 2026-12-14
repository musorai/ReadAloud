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
        assertEquals(listOf("listened", "rated", "subthreshold", "unrated"), ranked.map { it.book.id })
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
        val first = PopularRanking.rank(input).map { it.book.id }
        val second = PopularRanking.rank(input).map { it.book.id }
        assertEquals(first, second)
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
