// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.repository.FeedbackEvent
import org.readaloud.app.domain.repository.FeedbackTargetKind
import org.readaloud.app.testing.FakeRecommendationFeedbackRepository

/**
 * The recommendation feedback semantics and rating tie-break eligibility
 * (discovery design section 2): per-distinct-target ×0.75 weighting floored
 * at 0.5, no-reason dismissals never changing weights, idempotent legacy
 * import, undo removing exactly its event, and the 20/25/50-vote rules.
 */
class FeedbackWeightsAndEngineTest {

    private fun event(id: String, group: String?, target: String) = FeedbackEvent(
        id = id, targetKind = FeedbackTargetKind.CONNECTED_RECORDING,
        targetKey = target, reasonGroupId = group, recordedAtEpochMs = 0L, legacyImport = false,
    )

    // --- FeedbackWeights (pure) ---

    @Test
    fun secondDistinctTargetCompoundsThePenaltyFlooredAtHalf() {
        val groupOf: (FeedbackEvent) -> String? = { it.reasonGroupId }
        val one = FeedbackWeights.compute(listOf(event("1", "interest:fantasy_scifi", "LIBRIVOX:a")), groupOf)
        assertEquals(0.75, one["interest:fantasy_scifi"]!!, 1e-9)

        val two = FeedbackWeights.compute(
            listOf(
                event("1", "interest:fantasy_scifi", "LIBRIVOX:a"),
                event("2", "interest:fantasy_scifi", "LIBRIVOX:b"),
            ),
            groupOf,
        )
        // 0.75 × 0.75 = 0.5625 — above the floor.
        assertEquals(0.5625, two["interest:fantasy_scifi"]!!, 1e-9)

        // The floor: a third distinct target cannot go below 0.5.
        val three = FeedbackWeights.compute(
            listOf(
                event("1", "interest:fantasy_scifi", "LIBRIVOX:a"),
                event("2", "interest:fantasy_scifi", "LIBRIVOX:b"),
                event("3", "interest:fantasy_scifi", "LIBRIVOX:c"),
            ),
            groupOf,
        )
        assertEquals(0.5, three["interest:fantasy_scifi"]!!, 1e-9)
    }

    @Test
    fun noReasonDismissalsNeverChangeWeights() {
        val weights = FeedbackWeights.compute(listOf(event("1", null, "LIBRIVOX:a"))) { it.reasonGroupId }
        assertTrue(weights.isEmpty())
    }

    @Test
    fun repeatedDismissalsOfTheSameTargetCountOnce() {
        val weights = FeedbackWeights.compute(
            listOf(
                event("1", "interest:detective_thriller", "AKNIGA:1"),
                event("2", "interest:detective_thriller", "AKNIGA:1"),
            ),
        ) { it.reasonGroupId }
        assertEquals(0.75, weights["interest:detective_thriller"]!!, 1e-9)
    }

    @Test
    fun theEngineRanksWeightedGroupsBelowUnaffectedOnes() {
        val fantasy = Book(id = "f1", source = BookSource.AKNINGA, title = "Fantasy", author = "A", genre = "Фантастика, фэнтези")
        val history = Book(id = "h1", source = BookSource.LIBRIVOX, title = "History", author = "B", genre = "History")
        val signals = RecommendationSignals(
            interestGenres = setOf("fantasy_scifi", "history"),
            feedbackWeights = mapOf("interest:fantasy_scifi" to 0.5),
        )
        val ranked = RecommendationEngine.plan(listOf(fantasy, history), signals)
        // Both match their interests; the dismissed group ranks last.
        assertEquals(2, ranked.size)
        assertEquals("h1", ranked.first().book.id)
        assertTrue(ranked.first().reason is RecommendationReason.InterestGenre)
    }

    @Test
    fun interestMatchingRequiresASourceThatCanActOnTheGenre() {
        // Litres cannot browse genres (P0 explicit zero) and the published
        // genre names the genre: the published-name route still matches.
        val litres = Book(id = "l1", source = BookSource.LITRES, title = "L", author = "A", genre = "fantasy_scifi")
        val ranked = RecommendationEngine.plan(listOf(litres), RecommendationSignals(interestGenres = setOf("fantasy_scifi")))
        assertTrue(ranked.single().reason is RecommendationReason.InterestGenre)
        // A source with NO action and NO published match yields no interest reason.
        val ia = Book(id = "i1", source = BookSource.INTERNET_ARCHIVE, title = "I", author = "A", genre = null)
        val none = RecommendationEngine.plan(listOf(ia), RecommendationSignals(interestGenres = setOf("fantasy_scifi")))
        assertTrue(none.isEmpty())
    }

    // --- Feedback store semantics (through the fake) ---

    @Test
    fun undoRemovesExactlyItsEventAndWeightsReDerive() = runTest {
        val store = FakeRecommendationFeedbackRepository()
        val first = store.record(FeedbackTargetKind.CONNECTED_RECORDING, "LIBRIVOX:a", "interest:fantasy_scifi")
        store.record(FeedbackTargetKind.CONNECTED_RECORDING, "LIBRIVOX:b", "interest:fantasy_scifi")
        assertEquals(0.5625, FeedbackWeights.compute(store.all()) { it.reasonGroupId }["interest:fantasy_scifi"]!!, 1e-9)

        store.remove(first.id)
        assertEquals(0.75, FeedbackWeights.compute(store.all()) { it.reasonGroupId }["interest:fantasy_scifi"]!!, 1e-9)
    }

    @Test
    fun legacyImportIsIdempotentAndCarriesNoPenalty() = runTest {
        val store = FakeRecommendationFeedbackRepository()
        store.importLegacy(listOf("AKNIGA:1", "AKNIGA:1"))
        store.importLegacy(listOf("AKNIGA:1", "LIBRIVOX:2"))
        assertEquals(setOf("AKNIGA:1", "LIBRIVOX:2"), store.suppressionKeys())
        assertTrue(store.all().filter { it.legacyImport }.all { it.reasonGroupId == null })
        assertTrue(FeedbackWeights.compute(store.all()) { it.reasonGroupId }.isEmpty())
    }

    @Test
    fun anEligibleRatingPromotesACandidateWithinItsReasonGroup() {
        // Design section 2 / E04: a 20-vote published rating breaks relevance
        // ties INSIDE a reason group — the taste match stays the gate, the
        // rating reorders among equally-matched candidates. The rated pick's
        // ACCESS is irrelevant to the promotion (a ratings provider that
        // cannot play the title does not demote it).
        val lowRated = Book(id = "low", source = BookSource.LITRES, title = "Low", author = "Author A", rating = 3.9, ratingCount = 400)
        val highRated = Book(id = "high", source = BookSource.LITRES, title = "High", author = "Author A", rating = 4.8, ratingCount = 900)
        val unproved = Book(id = "unp", source = BookSource.LITRES, title = "Unp", author = "Author A")
        val evidence = mapOf(
            "LITRES:low" to AttributedRating("LITRES", 3.9, 5.0, 400, RatingScope.RECORDING),
            "LITRES:high" to AttributedRating("LITRES", 4.8, 5.0, 900, RatingScope.RECORDING),
        )
        val signals = RecommendationSignals(
            follows = listOf(Follow(id = "f1", type = FollowEntityType.AUTHOR, source = BookSource.LITRES, externalId = "a", displayName = "Author A", followedAt = 0L)),
            ratingEvidence = evidence,
        )
        // Input order: unproved first — the eligible ratings must promote the
        // highly rated candidates above it, in score order.
        val ranked = RecommendationEngine.plan(listOf(unproved, lowRated, highRated), signals)
        assertEquals(listOf("high", "low", "unp"), ranked.map { it.book.id })
    }

    @Test
    fun aSubThresholdRatingNeverPromotes() {
        val unproved = Book(id = "unp", source = BookSource.LITRES, title = "Unp", author = "Author A")
        val barely = Book(id = "barely", source = BookSource.LITRES, title = "Barely", author = "Author A", rating = 5.0, ratingCount = 19)
        val evidence = mapOf(
            "LITRES:barely" to AttributedRating("LITRES", 5.0, 5.0, 19, RatingScope.RECORDING),
        )
        val signals = RecommendationSignals(
            follows = listOf(Follow(id = "f1", type = FollowEntityType.AUTHOR, source = BookSource.LITRES, externalId = "a", displayName = "Author A", followedAt = 0L)),
            ratingEvidence = evidence,
        )
        val ranked = RecommendationEngine.plan(listOf(unproved, barely), signals)
        // A perfect score on 19 votes (below the 20-vote bar) cannot promote.
        assertEquals(listOf("unp", "barely"), ranked.map { it.book.id })
    }

    @Test
    fun anUnknownProviderRatingNeedsTheStrictBar() {
        val unproved = Book(id = "unp", source = BookSource.INTERNET_ARCHIVE, title = "Unp", author = "Author A")
        val unknownProvider = Book(id = "up", source = BookSource.INTERNET_ARCHIVE, title = "Up", author = "Author A", rating = 4.9, ratingCount = 30)
        val evidence = mapOf(
            "INTERNET_ARCHIVE:up" to AttributedRating("INTERNET_ARCHIVE", 4.9, 5.0, 30, RatingScope.RECORDING),
        )
        val signals = RecommendationSignals(
            follows = listOf(Follow(id = "f1", type = FollowEntityType.AUTHOR, source = BookSource.INTERNET_ARCHIVE, externalId = "a", displayName = "Author A", followedAt = 0L)),
            ratingEvidence = evidence,
        )
        // 30 votes on a provider WITHOUT a documented baseline: below the
        // 50-vote bar → no promotion.
        val ranked = RecommendationEngine.plan(listOf(unproved, unknownProvider), signals)
        assertEquals(listOf("unp", "up"), ranked.map { it.book.id })
    }

    // --- RatingEligibility ---

    private fun rating(votes: Int?) = AttributedRating(
        provider = "Audible", score = 4.6, scale = 5.0, voteCount = votes,
        scope = RatingScope.RECORDING, dimension = "overall",
    )

    @Test
    fun theTwentyVoteBoundaryAppliesWithABaseline() {
        assertTrue(RatingEligibility.canInfluence(rating(20), hasBaseline = true))
        assertFalse(RatingEligibility.canInfluence(rating(19), hasBaseline = true))
        // With no baseline the bar is 50.
        assertFalse(RatingEligibility.canInfluence(rating(20), hasBaseline = false))
        assertTrue(RatingEligibility.canInfluence(rating(50), hasBaseline = false))
    }

    @Test
    fun missingVoteCountsCanNeverInfluence() {
        assertFalse(RatingEligibility.canInfluence(rating(null), hasBaseline = true))
        assertEquals(0, RatingEligibility.comparisonWeight(rating(null), hasBaseline = true))
    }

    @Test
    fun theDocumentedPriorIsWorthTwentyFiveVotes() {
        // 25 votes qualify with a baseline but NOT without one; the prior
        // weight applies to qualifying-but-sub-50 vote counts.
        assertTrue(RatingEligibility.canInfluence(rating(25), hasBaseline = true))
        assertFalse(RatingEligibility.canInfluence(rating(25), hasBaseline = false))
        assertEquals(25, RatingEligibility.comparisonWeight(rating(25), hasBaseline = true))
        assertEquals(30, RatingEligibility.comparisonWeight(rating(30), hasBaseline = true))
    }
}
