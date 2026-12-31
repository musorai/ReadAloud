// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.components

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.RatingScope

class CompactRatingTest {

    private fun rating(score: Double, votes: Int?, scale: Double = 5.0) = AttributedRating(
        provider = "Test", score = score, scale = scale, voteCount = votes,
        scope = RatingScope.RECORDING,
    )

    @Test
    fun lowVoteRatingsAreDisplayedInEveryList() {
        // 2 votes would never qualify for Top rated, but rating exists and must show.
        val label = compactRatingLabel(rating(5.0, 2), Locale.US)
        assertNotNull(label)
        assertTrue(label!!.contains("5.0"))
        assertTrue(label.contains("2"))
    }

    @Test
    fun ratingWithoutVoteCountStillShowsScore() {
        val label = compactRatingLabel(rating(4.8, null), Locale.US)
        assertNotNull(label)
        assertTrue(label!!.contains("4.8"))
        assertTrue(!label.contains("·"))
    }

    @Test
    fun zeroPlaceholderAndOutOfScaleScoresAreNeverShown() {
        assertNull(compactRatingLabel(rating(0.0, 10), Locale.US))
        assertNull(compactRatingLabel(rating(5.5, 100, scale = 5.0), Locale.US))
        assertNull(compactRatingLabel(rating(-1.0, 10), Locale.US))
    }

    @Test
    fun compactVotesLabelUsesCanonicalBucketsAndBothOverloads() {
        assertNull(compactVotesLabel(null as Long?, Locale.US))
        assertNull(compactVotesLabel(0, Locale.US))
        assertNull(compactVotesLabel(-1L, Locale.US))
        assertEquals("999", compactVotesLabel(999L, Locale.US))
        assertEquals("1k", compactVotesLabel(1000L, Locale.US))
        assertEquals("1.4k", compactVotesLabel(1400, Locale.US))
        assertEquals("1.4k", compactVotesLabel(1400L, Locale.US))
        assertEquals("15k", compactVotesLabel(15_400L, Locale.US))
        assertEquals("999k", compactVotesLabel(999_600L, Locale.US))
        assertEquals("1.2M", compactVotesLabel(1_200_000L, Locale.US))
        assertEquals("1,4k", compactVotesLabel(1400, Locale("ru")))
    }

    @Test
    fun cardRatingLabelFormatsScoreAndCompactVotes() {
        assertEquals("4.9 (1.4k)", cardRatingLabel(rating(4.9, 1368), Locale.US))
        assertEquals("4.72 (754)", cardRatingLabel(rating(4.72, 754), Locale.US))
        assertEquals("4.8 (4)", cardRatingLabel(rating(4.8, 4), Locale.US))
        assertEquals("4,9 (1,4k)", cardRatingLabel(rating(4.9, 1368), Locale("ru")))
        assertNull(cardRatingLabel(rating(0.0, 10), Locale.US))
    }

    @Test
    fun rowRatingLabelUsesExactVotesAndKeepsNonFiveScaleVisible() {
        assertEquals("★ 4.7 · 8,321", rowRatingLabel(rating(4.7, 8321), Locale.US))
        assertEquals("★ 8.5 / 10 · 100", rowRatingLabel(rating(8.5, 100, scale = 10.0), Locale.US))
    }

    @Test
    fun bookAttributedRatingRejectsPlaceholdersButKeepsOneVote() {
        fun book(score: Double, votes: Int?) = Book(
            id = "book",
            source = BookSource.AKNINGA,
            title = "Title",
            author = "Author",
            rating = score,
            ratingCount = votes,
        )

        assertNull(bookAttributedRating(book(0.0, 10), "akniga"))
        assertNull(bookAttributedRating(book(-1.0, 10), "akniga"))
        assertNull(bookAttributedRating(book(4.3, 0), "akniga"))

        val published = bookAttributedRating(book(4.3, 1), "akniga")
        assertNotNull(published)
        assertEquals(4.3, published!!.score, 1e-9)
        assertEquals(1, published.voteCount)
    }
}
