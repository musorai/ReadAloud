// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingsPresentationTest {

    private fun entry(
        providerId: String,
        storefront: String = "US",
        score: Double = 4.5,
        votes: Int? = 100,
        scope: RatingScope = RatingScope.RECORDING,
        rankFreshness: Int = RANK_SNAPSHOT_DEFAULT,
        observedAtEpochMs: Long = 100L,
    ) = SourceRatingEntry(
        providerId = providerId,
        storefront = storefront,
        label = defaultProviderBrandLabel(providerId, storefront),
        rating = AttributedRating(providerId, score, 5.0, votes, scope),
        listingId = "$providerId-listing",
        rankFreshness = rankFreshness,
        observedAtEpochMs = observedAtEpochMs,
    )

    @Test
    fun singleNativeRatingIsNotPresentedAsCombined() {
        val native = entry("LITRES", storefront = "RU", rankFreshness = RANK_DETAIL)

        val presentation = buildRatingsPresentation(native, emptyList(), emptyList())

        assertFalse(presentation.primaryIsCombined)
        assertEquals(1, presentation.recording?.rows?.size)
        assertEquals(native, presentation.recording?.rows?.single())
        assertTrue(presentation.hasAnyPublishedRating)
    }

    @Test
    fun nativeAndTwoSourcesProduceWeightedGroupWithNativeRowFirst() {
        val native = entry("AUDIBLE", score = 4.0, votes = 100, rankFreshness = RANK_DETAIL)
        val apple = entry("APPLE_BOOKS", score = 5.0, votes = 200)
        val litres = entry("LITRES", storefront = "RU", score = 3.0, votes = 300)

        val presentation = buildRatingsPresentation(native, listOf(apple, litres), emptyList())

        assertTrue(presentation.primaryIsCombined)
        assertEquals(3.83, presentation.primaryGroup?.score ?: 0.0, 0.0)
        assertEquals(3, presentation.primaryGroup?.weightedSourceCount)
        assertEquals(listOf("AUDIBLE", "LITRES", "APPLE_BOOKS"), presentation.recording?.rows?.map { it.providerId })
        assertEquals(native, presentation.recording?.rows?.first())
    }

    @Test
    fun multipleVoteLessRowsRemainVisibleWithoutAnInventedAverage() {
        val rows = listOf(
            entry("AUDIBLE", votes = null),
            entry("APPLE_BOOKS", votes = null),
            entry("LITRES", storefront = "RU", votes = null),
        )

        val presentation = buildRatingsPresentation(null, rows, emptyList())

        assertNull(presentation.recording?.combined)
        assertNull(presentation.primaryGroup)
        assertEquals(3, presentation.recording?.rows?.size)
        assertTrue(presentation.hasAnyPublishedRating)
    }

    @Test
    fun nativeGoodreadsRatingStaysWorkScopedButNeverJoinsCrossSourceMath() {
        val native = entry("GOODREADS", storefront = "GLOBAL", score = 4.14, scope = RatingScope.WORK)
        val crossSourceGoodreads = entry(
            "GOODREADS",
            storefront = "GLOBAL",
            score = 4.9,
            votes = 9_000,
            scope = RatingScope.WORK,
        )

        val presentation = buildRatingsPresentation(native, emptyList(), listOf(crossSourceGoodreads))

        assertEquals(listOf(native), presentation.work?.rows)
        assertNull(presentation.work?.combined)
        assertNull(presentation.primaryGroup)
        assertFalse(presentation.primaryIsCombined)
        assertTrue(presentation.hasAnyPublishedRating)
    }

    @Test
    fun filteringDisabledProvidersRecomputesCombinedScoreAndDropsEmptyGroups() {
        val audible = entry("AUDIBLE", score = 4.0, votes = 100, rankFreshness = RANK_DETAIL)
        val litres = entry("LITRES", storefront = "RU", score = 5.0, votes = 300)
        val presentation = buildRatingsPresentation(audible, listOf(litres), emptyList())
        assertTrue(presentation.primaryIsCombined)

        val filtered = filterPresentationToEnabled(presentation, setOf("AUDIBLE"))

        assertEquals(listOf("AUDIBLE"), filtered.recording?.rows?.map { it.providerId })
        assertEquals(4.0, filtered.primaryGroup?.score ?: 0.0, 0.0)
        assertFalse(filtered.primaryIsCombined)
        assertFalse(filterPresentationToEnabled(presentation, emptySet()).hasAnyPublishedRating)
    }

    @Test
    fun newerEqualRankSnapshotBeatsNativeWithoutLosingNativeRowPosition() {
        val native = entry("AUDIBLE", score = 4.0, rankFreshness = RANK_DETAIL, observedAtEpochMs = 100)
        val fresher = native.copy(
            rating = native.rating.copy(score = 4.8),
            observedAtEpochMs = 200,
        )

        val presentation = buildRatingsPresentation(native, listOf(fresher), emptyList())

        assertEquals(listOf(fresher), presentation.recording?.rows)
        assertEquals(4.8, presentation.primaryGroup?.score ?: 0.0, 0.0)
    }
}
