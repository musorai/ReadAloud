package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileRankingTest {
    private fun candidate(number: Int, taste: Double?, language: String = "en", work: String? = null) =
        ProfileCandidate(
            book = Book("book-$number", BookSource.LIBRIVOX, "Book $number", "Writer${'a' + (number / 26)}${'a' + (number % 26)}",
                language = language, durationMs = 1_000, workKey = work),
            access = AccessKind.FULL, taste = taste,
        )

    private fun rank(profile: DiscoveryProfile, candidates: List<ProfileCandidate>, completed: Set<String> = emptySet()) =
        ProfileRanking.rank(profile, candidates, setOf(BookSource.LIBRIVOX), true,
            emptySet(), completed, null, emptySet(), 1_000_000, 3)

    @Test
    fun chartMatchPromotesAnAccessibleEditionWithoutInventingItsRating() {
        val books = (1..6).map { candidate(it, null).copy(chartPosition = if (it == 6) 0 else null) }
        val top = rank(DiscoveryProfile("charts"), books).first()
        assertEquals("book-6", top.book.id)
        assertTrue(top.chartSignal)
        assertEquals(null, top.book.rating)
        val library = rank(DiscoveryProfile("mine", kind = ProfileKind.MY_LIBRARY),
            books + candidate(7, null).copy(localCopy = true))
        assertEquals("book-7", library.single().book.id)
    }

    @Test
    fun ranksTheFullPoolAndRedistributesSignalWeightsBeforeTruncating() {
        val candidates = (1..5).map { candidate(it, 0.1) } + candidate(6, 0.9)
        val snapshot = rank(DiscoveryProfile("preset"), candidates)
        assertEquals("book-6", snapshot.first().book.id)
        assertEquals((0.9 * 25 + 15) / 40, snapshot.first().score, 0.00001)
        assertEquals(ProfileReason.TASTE, snapshot.first().reason)
    }

    @Test
    fun zeroWeightsRestoreBalancedAndConstraintsApplyBeforeChoosingTheEdition() {
        val profile = DiscoveryProfile("preset", languages = listOf("en"), maxMinutes = 1)
        val zero = ProfileWeights(0, 0, 0, 0, 0, 0, 0)
        val candidates = listOf(
            candidate(1, 1.0, "ru", "work"), candidate(2, 0.9, "en", "work"),
            candidate(3, 0.8, "en", "completed"), candidate(4, 0.2),
        )
        assertEquals(listOf("book-2", "book-4"), rank(profile, candidates, setOf("completed")).map { it.book.id })
        assertEquals(rank(profile, candidates), rank(profile.copy(weights = zero), candidates))
        assertTrue(rank(profile, candidates, setOf("completed")).none { it.book.workKey == "completed" })
    }

    @Test
    fun onlyOneRecommendationPerKnownSeriesAndNoGroupingOfMissingIds() {
        val rows = (1..4).map { n ->
            val entry = candidate(n, 1.0 / n)
            entry.copy(book = entry.book.copy(seriesId = if (n <= 2) "series" else ""))
        }
        assertEquals(listOf("book-1", "book-3", "book-4"),
            rank(DiscoveryProfile("p"), rows).map { it.book.id })
    }

    @Test
    fun explorationAffectsTheVisiblePrefixEvenWithMoreThanOnePage() {
        val pool = (1..40).map {
            candidate(it, if (it <= 30) 1.0 else 0.7).copy(knownCreator = it <= 30)
        }
        val picks = ProfileRanking.rank(DiscoveryProfile("p", exploration = 30), pool,
            setOf(BookSource.LIBRIVOX), true, emptySet(), emptySet(), null, emptySet(), 1234)
        assertEquals(30, picks.distinctBy { it.book.id }.size)
        assertEquals(3, picks.take(10).count { it.book.id.removePrefix("book-").toInt() > 30 })
    }
}
