// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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

    private fun rank(
        profile: DiscoveryProfile,
        candidates: List<ProfileCandidate>,
        completed: Set<String> = emptySet(),
        limit: Int = 3,
    ) = ProfileRanking.rank(profile, candidates, setOf(BookSource.LIBRIVOX), true,
        emptySet(), completed, null, emptySet(), 1_000_000, limit)

    private fun ratedCandidate(id: String, score: Double, votes: Int?, provider: String = "Audible", scale: Double = 5.0) =
        ProfileCandidate(
            book = Book(id, BookSource.LIBRIVOX, "Title $id", "Writer $id"),
            access = AccessKind.FULL,
            rating = AttributedRating(provider, score, scale, votes, RatingScope.RECORDING),
        )

    private fun topRatedPool(candidates: List<ProfileCandidate>) = ProfileRanking.rank(
        DiscoveryProfile("top", kind = ProfileKind.TOP_RATED), candidates,
        setOf(BookSource.LIBRIVOX), true, emptySet(), emptySet(), null, emptySet(), 1_000_000, 50,
    )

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

    @Test
    fun topRatedShrinksFiveStarOutlierTowardProviderBaselineSoVolumeBeatsTwentyVotes() {
        val fillers = (1..8).map { ratedCandidate("fill-$it", 4.4, 100) }
        val pool = listOf(ratedCandidate("fiveOfTwenty", 5.0, 20), ratedCandidate("fourEightOf5000", 4.8, 5000)) + fillers
        val ranked = topRatedPool(pool)
        assertEquals("fourEightOf5000", ranked.first().book.id)
        assertEquals("fiveOfTwenty", ranked[1].book.id)
        assertEquals((5000 * 4.8 + 25 * RATING_PRIOR_MEAN) / 5025, ranked.first().score, 1e-9)
        assertTrue(ranked.first().score > ranked[1].score)
    }

    @Test
    fun topRatedDoesNotOverweightVoteVolumeAgainstHigherScore() {
        val pool = listOf(ratedCandidate("highVotes", 4.7, 50_000), ratedCandidate("betterScore", 4.9, 1_000))
        val ranked = topRatedPool(pool)
        assertEquals(listOf("betterScore", "highVotes"), ranked.map { it.book.id })
        assertTrue(ranked[0].score > ranked[1].score)
    }

    @Test
    fun topRatedEqualVoteCountPrefersHigherScoreAndEnforcesTwentyVoteGate() {
        val pool = listOf(
            ratedCandidate("equalLower", 4.8, 100),
            ratedCandidate("equalHigher", 5.0, 100),
            ratedCandidate("nineteen", 5.0, 19),
            ratedCandidate("nullVotes", 5.0, null),
            ratedCandidate("zeroPlaceholder", 0.0, 500),
        )
        assertEquals(listOf("equalHigher", "equalLower"), topRatedPool(pool).map { it.book.id })
    }

    @Test
    fun topRatedScoresStayStableWhenMorePoolItemsArrive() {
        val target = ratedCandidate("target", 4.8, 200)
        val alone = topRatedPool(listOf(target)).single()
        val withMore = topRatedPool(
            listOf(target) + (1..10).map { ratedCandidate("later$it", 3.5 + it * 0.1, 50) },
        ).single { it.book.id == "target" }
        assertEquals(alone.score, withMore.score, 1e-9)
        assertEquals((200 * 4.8 + 25 * RATING_PRIOR_MEAN) / 225, alone.score, 1e-9)
    }

    @Test
    fun topRatedBreaksShrunkTiesByVotesThenScoreThenBookKeyDeterministically() {
        val pool = listOf(
            ratedCandidate("z-same", 4.8, 500),
            ratedCandidate("a-same", 4.8, 500),
            ratedCandidate("moreVotes", 4.8, 900),
        )
        val first = topRatedPool(pool)
        assertEquals(listOf("moreVotes", "a-same", "z-same"), first.map { it.book.id })
        assertEquals(first.map { it.book.id }, topRatedPool(pool.reversed()).map { it.book.id })
    }

    @Test
    fun publishedRatingShrinkageNormalizesScaleAndAppliesPriorStrength() {
        val rating = AttributedRating("P", 9.8, 10.0, 100, RatingScope.RECORDING)
        assertEquals(4.9, rating.score5(), 1e-9)
        assertEquals((100 * 4.9 + 25 * 4.4) / 125, publishedRatingShrinkage(rating, 4.4), 1e-9)
        assertEquals(publishedRatingShrinkage(rating, 4.4, 25.0),
            publishedRatingShrinkage(rating, 4.4), 1e-9)
        val noVotes = rating.copy(voteCount = null)
        assertEquals(4.4, publishedRatingShrinkage(noVotes, 4.4), 1e-9)
    }

    @Test
    fun defaultPriorMatchesDocumentedConstant() {
        val emptyOnly = AttributedRating("Empty", 5.0, 5.0, 0, RatingScope.RECORDING)
        assertEquals(4.5, RATING_PRIOR_MEAN, 1e-9)
        assertEquals(RATING_PRIOR_MEAN, publishedRatingShrinkage(emptyOnly), 1e-9)
    }

    @Test
    fun byPublishedRatingOrdersByShrunkScoreThenVoteCount() {
        val fewVotes = AttributedRating("P", 4.5, 5.0, 100, RatingScope.RECORDING)
        val manyVotes = AttributedRating("P", 4.5, 5.0, 500, RatingScope.RECORDING)
        val higher = AttributedRating("P", 4.6, 5.0, 100, RatingScope.RECORDING)
        assertEquals(listOf(manyVotes, fewVotes), listOf(fewVotes, manyVotes).sortedWith(byPublishedRating { it }))
        assertEquals(listOf(higher, fewVotes), listOf(fewVotes, higher).sortedWith(byPublishedRating { it }))
    }
}
