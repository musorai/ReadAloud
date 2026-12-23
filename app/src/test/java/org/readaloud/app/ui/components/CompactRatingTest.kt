package org.readaloud.app.ui.components

import java.util.Locale
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.AttributedRating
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
}
