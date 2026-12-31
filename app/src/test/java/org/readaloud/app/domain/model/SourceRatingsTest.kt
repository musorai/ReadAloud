// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceRatingsTest {

    private fun entry(
        providerId: String = ExternalProviderId.AUDIBLE.name,
        storefront: String = "US",
        score: Double = 4.5,
        scale: Double = 5.0,
        votes: Int? = 100,
        scope: RatingScope = RatingScope.RECORDING,
        source: BookSource? = null,
        observedAtEpochMs: Long = 0L,
        rankFreshness: Int = RANK_SNAPSHOT_DEFAULT,
        listingId: String? = null,
        label: String = providerId,
    ) = SourceRatingEntry(
        providerId = providerId,
        storefront = storefront,
        label = label,
        rating = AttributedRating(
            provider = label,
            score = score,
            scale = scale,
            voteCount = votes,
            scope = scope,
        ),
        source = source,
        listingId = listingId,
        observedAtEpochMs = observedAtEpochMs,
        rankFreshness = rankFreshness,
    )

    @Test
    fun whitelistRejectsGoodreadsAndAbsWithoutChangingLegacyPublication() {
        val goodreads = entry(
            providerId = ExternalProviderId.GOODREADS.name,
            score = 4.2,
            votes = 10,
            scope = RatingScope.WORK,
            label = "Goodreads",
        )
        val abs = entry(
            providerId = BookSource.ABS_SERVER.name,
            source = BookSource.ABS_SERVER,
        )

        assertTrue(goodreads.rating.isPublished())
        assertTrue(
            AttributedRating("Goodreads", 4.2, 5.0, 10, RatingScope.WORK).isPublished(),
        )
        assertFalse(goodreads.isPublished())
        assertFalse(abs.isPublished())
        assertNull(combineSourceRatings(listOf(goodreads, abs)))

        val audible = entry(score = 4.8)
        val group = combineSourceRatings(listOf(goodreads, abs, audible))
        assertNotNull(group)
        assertEquals(4.8, group!!.score, 0.0)
        assertEquals(listOf(audible), group.contributors)
    }

    @Test
    fun placeholderRatingsNeverContribute() {
        val invalid = listOf(
            entry(score = 0.0),
            entry(score = -1.0),
            entry(score = Double.NaN),
            entry(score = 5.1),
            entry(scale = 0.0),
            entry(scale = -5.0),
            entry(votes = 0),
        )

        invalid.forEach { candidate ->
            assertFalse(candidate.rating.isPublished())
            assertNull(combineSourceRatings(listOf(candidate)))
            val withValid = combineSourceRatings(listOf(candidate, entry(score = 4.7)))
            assertEquals(4.7, withValid!!.score, 0.0)
            assertEquals(1, withValid.contributors.size)
        }
    }

    @Test
    fun lowVotesAndMissingVotesRemainDisplayable() {
        val lowVotes = combineSourceRatings(listOf(entry(score = 4.8, votes = 2)))
        assertNotNull(lowVotes)
        assertEquals(CombinedRatingGroup.Mode.SINGLE, lowVotes!!.mode)
        assertEquals(2, lowVotes.votes)
        assertTrue(ResolvedCardRating(lowVotes).display.isPublished())

        val scoreOnly = combineSourceRatings(listOf(entry(score = 4.6, votes = null)))
        assertNotNull(scoreOnly)
        assertEquals(CombinedRatingGroup.Mode.SCORE_ONLY, scoreOnly!!.mode)
        assertNull(scoreOnly.votes)
        assertEquals(0, scoreOnly.weightedSourceCount)
        assertTrue(ResolvedCardRating(scoreOnly).display.isPublished())
    }

    @Test
    fun tenScaleRatingsNormalizeForSingleAndScoreOnlyDisplay() {
        listOf(
            50 to CombinedRatingGroup.Mode.SINGLE,
            null to CombinedRatingGroup.Mode.SCORE_ONLY,
        ).forEach { (votes, mode) ->
            val group = combineSourceRatings(
                listOf(entry(score = 8.5, scale = 10.0, votes = votes)),
            )
            assertNotNull(group)
            assertEquals(mode, group!!.mode)
            assertEquals(4.25, group.score, 0.0)

            val display = ResolvedCardRating(group).display
            assertEquals(5.0, display.scale, 0.0)
            assertEquals(4.25, display.score, 0.0)
            assertTrue(display.isPublished())
        }
    }

    @Test
    fun weightedMeanRoundsHalfUpAndRetainsRawMean() {
        val group = combineSourceRatings(
            listOf(
                entry(providerId = ExternalProviderId.AUDIBLE.name, score = 4.78, votes = 100),
                entry(providerId = ExternalProviderId.APPLE_BOOKS.name, score = 4.79, votes = 100),
            ),
        )

        assertNotNull(group)
        assertEquals(4.79, group!!.score, 0.0)
        assertEquals(4.785, group.rawMean!!, 0.000000000001)
        assertEquals(CombinedRatingGroup.Mode.WEIGHTED, group.mode)
    }

    @Test
    fun weightedMeanUsesVotesAsWeights() {
        val audibleVotes = 1_368
        val appleVotes = 4_800
        val expectedRaw = BigDecimal.valueOf(audibleVotes.toLong())
            .multiply(BigDecimal.valueOf(4.9))
            .add(
                BigDecimal.valueOf(appleVotes.toLong())
                    .multiply(BigDecimal.valueOf(4.8)),
            )
            .divide(
                BigDecimal.valueOf((audibleVotes + appleVotes).toLong()),
                MathContext.DECIMAL64,
            )
            .toDouble()
        val expected = BigDecimal.valueOf(expectedRaw)
            .setScale(2, RoundingMode.HALF_UP)
            .toDouble()

        val group = combineSourceRatings(
            listOf(
                entry(
                    providerId = ExternalProviderId.AUDIBLE.name,
                    score = 4.9,
                    votes = audibleVotes,
                ),
                entry(
                    providerId = ExternalProviderId.APPLE_BOOKS.name,
                    score = 4.8,
                    votes = appleVotes,
                ),
            ),
        )

        assertNotNull(group)
        assertEquals(4.82, expected, 0.0)
        assertEquals(expected, group!!.score, 0.0)
        assertEquals(expectedRaw, group.rawMean!!, 0.000000000001)
        assertEquals(audibleVotes + appleVotes, group.votes)
        assertEquals(2, group.contributors.size)
        assertEquals(2, group.weightedSourceCount)
        assertTrue(ResolvedCardRating(group).isCombined)
    }

    @Test
    fun weightedAndVotelessEntriesUseOnlyWeightedScores() {
        val weighted = entry(
            providerId = ExternalProviderId.AUDIBLE.name,
            score = 4.8,
            votes = 100,
        )
        val voteless = entry(
            providerId = ExternalProviderId.APPLE_BOOKS.name,
            score = 2.0,
            votes = null,
        )
        val group = combineSourceRatings(listOf(weighted, voteless))

        assertNotNull(group)
        assertEquals(4.8, group!!.score, 0.0)
        assertEquals(100, group.votes)
        assertEquals(1, group.weightedSourceCount)
        assertEquals(2, group.contributors.size)
        assertEquals(CombinedRatingGroup.Mode.WEIGHTED, group.mode)
        assertFalse(ResolvedCardRating(group).isCombined)
    }

    @Test
    fun multipleVotelessEntriesHaveNoCombinedScore() {
        val entries = listOf(
            entry(providerId = ExternalProviderId.AUDIBLE.name, votes = null),
            entry(providerId = ExternalProviderId.APPLE_BOOKS.name, votes = null),
        )

        assertNull(combineScopeGroup(entries, RatingScope.RECORDING))
        assertNull(combineSourceRatings(entries))
    }

    @Test
    fun dedupeUsesRankThenObservationThenVotesThenListingId() {
        val default = entry(score = 4.1, rankFreshness = RANK_SNAPSHOT_DEFAULT, listingId = "old")
        val detail = entry(score = 4.9, rankFreshness = RANK_DETAIL, listingId = "detail")
        assertEquals(
            listOf(detail),
            dedupeSourceEntries(listOf(default, detail)),
        )

        val older = entry(score = 4.2, rankFreshness = RANK_POOL, observedAtEpochMs = 100L)
        val newer = entry(score = 4.3, rankFreshness = RANK_POOL, observedAtEpochMs = 200L)
        assertEquals(
            listOf(newer),
            dedupeSourceEntries(listOf(newer, older)),
        )

        val fewerVotes = entry(score = 4.4, votes = 10)
        val moreVotes = entry(score = 4.5, votes = 20)
        assertEquals(
            listOf(moreVotes),
            dedupeSourceEntries(listOf(fewerVotes, moreVotes)),
        )

        val listingB = entry(listingId = "b")
        val listingA = entry(listingId = "a")
        assertEquals(
            listOf(listingA),
            dedupeSourceEntries(listOf(listingB, listingA)),
        )
    }

    @Test
    fun preferredStorefrontIsAppliedBeforeFreshnessDedupe() {
        val us = entry(
            storefront = "US",
            score = 4.1,
            rankFreshness = RANK_SNAPSHOT_DEFAULT,
            observedAtEpochMs = 1L,
        )
        val gb = entry(
            storefront = "GB",
            score = 4.9,
            rankFreshness = RANK_DETAIL,
            observedAtEpochMs = 9_999L,
        )

        val preferred = dedupeSourceEntries(listOf(us, gb), preferredStorefront = "US")
        assertEquals(listOf(us), preferred)
        assertFalse(preferred.any { it.storefront == "GB" })
        assertEquals(2, dedupeSourceEntries(listOf(us, gb)).size)

        val appleGb = entry(providerId = ExternalProviderId.APPLE_BOOKS.name, storefront = "GB")
        val deduped = dedupeSourceEntries(
            listOf(us, gb, appleGb),
            preferredStorefront = "US",
        )
        assertEquals(listOf(appleGb, us), deduped)
    }

    @Test
    fun scopesAreNeverMixed() {
        val recording = entry(
            providerId = ExternalProviderId.AUDIBLE.name,
            score = 4.8,
            votes = 100,
            scope = RatingScope.RECORDING,
        )
        val work = entry(
            providerId = ExternalProviderId.APPLE_BOOKS.name,
            score = 3.0,
            votes = 10_000,
            scope = RatingScope.WORK,
        )

        val primary = combineSourceRatings(listOf(work, recording))
        assertNotNull(primary)
        assertEquals(RatingScope.RECORDING, primary!!.scope)
        assertEquals(4.8, primary.score, 0.0)
        assertEquals(listOf(recording), primary.contributors)

        val workGroup = combineScopeGroup(listOf(work), RatingScope.WORK)
        assertNotNull(workGroup)
        assertEquals(RatingScope.WORK, workGroup!!.scope)
        assertEquals(3.0, workGroup.score, 0.0)
        assertEquals(work, combineSourceRatings(listOf(work))?.contributors?.single())
    }

    @Test
    fun dedupeCanRetainPublishedNonWhitelistRowsForPresentation() {
        val goodreads = entry(
            providerId = ExternalProviderId.GOODREADS.name,
            scope = RatingScope.WORK,
        )
        val unpublished = entry(
            providerId = ExternalProviderId.GOODREADS.name,
            score = 0.0,
            scope = RatingScope.WORK,
        )

        assertEquals(
            listOf(goodreads),
            dedupeSourceEntries(
                listOf(goodreads, unpublished),
                whitelistOnly = false,
            ),
        )
    }

    @Test
    fun marketCodeAndUsGbNormalizationFollowStorefrontResolution() {
        assertEquals("GB", normalizeUsGb("GB"))
        assertEquals("GB", normalizeUsGb("gb"))
        assertEquals("US", normalizeUsGb("RU"))
        assertEquals("US", normalizeUsGb("US"))

        assertEquals("GB", resolveExternalMarketCode("GB", "US"))
        assertEquals("GB", resolveExternalMarketCode("UK", "US"))
        assertEquals("US", resolveExternalMarketCode("RU", "GB"))
        assertEquals("GB", resolveExternalMarketCode("AUTO", "GB"))
        assertEquals("US", resolveExternalMarketCode("AUTO", "RU"))
        assertEquals("US", resolveExternalMarketCode("AUTO", "unsupported"))
    }

    @Test
    fun providerLabelsAndRankConstantsMatchTheirCanonicalValues() {
        assertEquals(setOf("AUDIBLE", "APPLE_BOOKS", "LITRES", "KNIGAVUHE", "AKNINGA"), ALLOWED_RATING_PROVIDER_IDS)
        assertEquals(10, RANK_SNAPSHOT_DEFAULT)
        assertEquals(20, RANK_POOL)
        assertEquals(30, RANK_DETAIL)
        assertEquals("Audible US", defaultProviderBrandLabel("AUDIBLE", "US"))
        assertEquals("Apple Books GB", defaultProviderBrandLabel("APPLE_BOOKS", "GB"))
        assertEquals("Litres", defaultProviderBrandLabel("LITRES", "RU"))
        assertEquals("Knigavuhe", defaultProviderBrandLabel("KNIGAVUHE", "RU"))
        assertEquals("akniga", defaultProviderBrandLabel("AKNINGA", "RU"))
        assertEquals("Goodreads", defaultProviderBrandLabel("GOODREADS", "US"))
        assertEquals("OTHER", defaultProviderBrandLabel("OTHER", "US"))
    }
}
