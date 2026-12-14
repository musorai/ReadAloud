package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.home.HomeTags

/**
 * Popular across services (discovery design section 6; plan group E12): the
 * lane orders by PUBLISHED social proof only — listener counts above rated
 * (at the 20-vote boundary) above unproved — with the measure label on each
 * card, and hides entirely when nothing carries published proof.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class PopularE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun seedFeed(books: List<Book>) {
        // The new-releases feed is a ONE-SHOT cold-start fetch; the continue
        // lane is a live StateFlow the ViewModel observes — seeding through
        // it makes the proof-bearing candidates reach the Popular ranking
        // deterministically after launch.
        val now = System.currentTimeMillis()
        FakeHolder.playbackRepository.continueItems.value = books.map { b ->
            ContinueItem(
                book = b,
                position = org.readaloud.app.domain.model.PlaybackPosition(
                    b.id, b.source, "${b.id}-ch1", 60_000, now,
                ),
                chapterIndex = 1, chapterCount = 2, progressFraction = 0.3f, isFinished = false,
            )
        }
    }

    private fun book(id: String, source: BookSource, listeners: Long? = null, rating: Double? = null, ratingCount: Int? = null) =
        Book(
            id = id, source = source, title = "Book $id", author = "Author",
            rating = rating, ratingCount = ratingCount, listenersCount = listeners,
        )

    private val listenedCard = "${HomeTags.CARD}.POPULAR.YANDEX_BOOKS.listened"
    private val ratedCard = "${HomeTags.CARD}.POPULAR.AKNINGA.rated"
    private val unprovedCard = "${HomeTags.CARD}.POPULAR.LIBRIVOX.unp"

    /** The horizontal position of a card: the Popular lane is a ROW, so the
     *  ranking reads left-to-right. */
    private fun cardLeft(cardTag: String): Float =
        composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().first().boundsInRoot.left

    @Test
    fun popularLaneOrdersByPublishedProof() {
        seedFeed(
            listOf(
                book("unp", BookSource.LIBRIVOX),
                book("rated", BookSource.AKNINGA, rating = 4.8, ratingCount = 900),
                book("listened", BookSource.YANDEX_BOOKS, listeners = 914_000),
            ),
        )
        // Cold start loads the feed; the Popular lane renders below For you.
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.POPULAR")
        composeRule.awaitTag(listenedCard)
        composeRule.awaitTag(ratedCard)
        composeRule.awaitTag(unprovedCard)

        // Listener popularity first, then the rated book, unproved last —
        // left-to-right inside the lane's row.
        assertTrue(cardLeft(listenedCard) < cardLeft(ratedCard))
        assertTrue(cardLeft(ratedCard) < cardLeft(unprovedCard))
    }

    @Test
    fun popularHidesWhenNothingCarriesPublishedProof() {
        seedFeed(listOf(book("unp1", BookSource.LIBRIVOX), book("unp2", BookSource.AKNINGA)))
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.RECENTLY_AVAILABLE")
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${HomeTags.SHELF_SECTION}.POPULAR")
                .fetchSemanticsNodes().isEmpty()
        }
    }
}
