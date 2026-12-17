package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileRankingTest {
    private fun candidate(number: Int, taste: Double?, language: String = "en", work: String? = null) =
        ProfileCandidate(
            book = Book("book-$number", BookSource.LIBRIVOX, "Book $number", "Author $number",
                language = language, durationMs = 1_000, workKey = work),
            access = AccessKind.FULL, taste = taste,
        )

    private fun rank(profile: DiscoveryProfile, candidates: List<ProfileCandidate>, completed: Set<String> = emptySet()) =
        ProfileRanking.rank(profile, candidates, setOf(BookSource.LIBRIVOX), true,
            emptySet(), completed, null, emptySet(), 1_000_000, 3)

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
}
