package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.R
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

    /**
     * Reset BEFORE the activity launches (rule order 1, between the Hilt rule
     * and the compose rule): the activity's ViewModel reads the settings and
     * starts its collectors synchronously inside onCreate, which the compose
     * rule triggers before any @Before method — a reset only in @Before would
     * leave the first collect reading the previous test's leftover state,
     * and body-driven settings writes could conflate against it (StateFlow
     * compares full data-class equality).
     */
    @get:Rule(order = 1)
    val cleanGraphRule = org.junit.rules.TestRule { base, description ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                FakeHolder.reset()
                FakeHolder.scriptedExternalCharts.seedSampleCharts()
                if (description.methodName == "aChartOutageKeepsTheLocalPopularLane") {
                    FakeHolder.scriptedExternalCharts.pendingFailures = 2
                }
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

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

    private fun scrollToHomeLane(key: String) {
        composeRule.waitUntil(timeoutMillis = 8_000) {
            runCatching {
                composeRule.onNodeWithTag("home.shelves").performScrollToKey(key)
            }.isSuccess
        }
    }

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
        scrollToHomeLane("POPULAR")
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
        scrollToHomeLane("RECENTLY_AVAILABLE")
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.RECENTLY_AVAILABLE")
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${HomeTags.SHELF_SECTION}.POPULAR")
                .fetchSemanticsNodes().isEmpty()
        }
    }

    // --- Provider-published chart rows (English popularity, Audible charts) ---

    private val chartBestCard = "${HomeTags.CARD}.POPULAR.EXT.AUDIBLE.B0BEST001"
    private val chartTopCard = "${HomeTags.CARD}.POPULAR.EXT.AUDIBLE.B0TOPR001"

    private fun enableExternalCharts() {
        val current = FakeHolder.settingsRepository.state.value
        // OFF then ON: the activity launches BEFORE the @Before reset, so the
        // VM's first collect may already have processed includeExternal=true
        // (the previous test's leftover). A body write whose FULL value is
        // data-class equal to that processed value never re-emits (StateFlow
        // compares full equality), so the ON state also flips a field the
        // chart journeys do not assert on, making the emission distinct.
        FakeHolder.settingsRepository.state.value =
            current.copy(includeExternalInRecommendations = false)
        FakeHolder.settingsRepository.state.value =
            current.copy(
                includeExternalInRecommendations = true,
                externalSearchDisclosureSeen = true,
            )
    }

    @Test
    fun chartRowsJoinThePopularLaneWithMeasureLabelsAndRatings() {
        seedFeed(
            listOf(
                book("listened", BookSource.YANDEX_BOOKS, listeners = 914_000),
            ),
        )
        val searchesBefore = FakeHolder.scriptedExternalCatalog.requests.size

        enableExternalCharts()

        scrollToHomeLane("POPULAR")
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.POPULAR")
        composeRule.awaitTag(listenedCard)
        composeRule.awaitTag(chartBestCard)
        composeRule.awaitTag(chartTopCard)

        // Ordering inside the row: the local listener count (concrete
        // published value) first, then the provider's chart rows in the
        // provider's own order (feed-level tier).
        assertTrue(cardLeft(listenedCard) < cardLeft(chartBestCard))
        assertTrue(cardLeft(chartBestCard) < cardLeft(chartTopCard))

        // The chart cards carry the PUBLISHED rating (Audible's own) and the
        // measure labels that placed them — never a fabricated score.
        composeRule.onAllNodesWithText(
            String.format("★ %.1f", 4.7) + " · " + String.format("%,d", 8321),
        ).fetchSemanticsNodes().also { assertTrue(it.isNotEmpty()) }
        composeRule.onAllNodesWithText(
            composeRule.activity.getString(R.string.popular_measure_audible_best),
        ).fetchSemanticsNodes().also { assertTrue(it.isNotEmpty()) }
        composeRule.onAllNodesWithText(
            composeRule.activity.getString(R.string.popular_measure_audible_top),
        ).fetchSemanticsNodes().also { assertTrue(it.isNotEmpty()) }

        // Privacy: chart fetches are QUERY-LESS (no query parameter exists on
        // the chart surface). No SEARCH request fired from the Home path.
        assertEquals(searchesBefore, FakeHolder.scriptedExternalCatalog.requests.size)
    }

    @Test
    fun chartCardOpensTheSharedBookView() {
        seedFeed(listOf(book("unp", BookSource.LIBRIVOX)))
        enableExternalCharts()

        scrollToHomeLane("POPULAR")
        composeRule.awaitTag(chartBestCard)
        composeRule.onNodeWithTag(chartBestCard).performClick()

        // The shared view renders the retained chart row's published
        // evidence: cover frame, narrator, rating, measure label, summary.
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.DiscoveryBookTags.TITLE)
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.DiscoveryBookTags.EXTERNAL_DETAILS)
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.DiscoveryBookTags.RATING_ROW)
        composeRule.onNodeWithText(
            String.format("★ %.1f", 4.7) + " · " + String.format("%,d", 8321),
        ).assertExists()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.discovery_book_narrated_by, "Known Narrator"),
        ).assertExists()
        composeRule.onNodeWithText("A scripted publisher summary of the bestseller.").assertExists()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.popular_measure_audible_best),
        ).assertExists()
    }

    @Test
    fun continueListeningExpandsAndCollapsesOnHome() {
        seedFeed(listOf(book("first", BookSource.LIBRIVOX), book("second", BookSource.LIBRIVOX)))
        val control = "${HomeTags.SEE_ALL}.CONTINUE_LISTENING"
        composeRule.awaitTag(control)
        composeRule.onNodeWithTag(control).performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_show_less)).assertExists()
        composeRule.onNodeWithTag(control).performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.home_show_less)).assertDoesNotExist()
    }

    @Test
    fun popularSeeAllKeepsTheRankedRowsAndTheirRatings() {
        seedFeed(listOf(book("rated", BookSource.AKNINGA, rating = 4.8, ratingCount = 900)))
        scrollToHomeLane("POPULAR")
        composeRule.onNodeWithTag("${HomeTags.SEE_ALL}.POPULAR").performClick()
        composeRule.awaitTag("shelfList.row.AKNINGA.rated")
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_votes, 900)).assertExists()
    }

    @Test
    fun nativeTopRatedSeeAllKeepsTheChartAndOpensItsRecordingEvidence() {
        val tag = "${HomeTags.SEE_ALL}.NATIVE_CHART.AUDIBLE_TOP_RATED"
        composeRule.waitUntil(timeoutMillis = 8_000) {
            listOf("GB", "US").any { market ->
                runCatching {
                    composeRule.onNodeWithTag("home.shelves").performScrollToKey("NATIVE_CHART:$market:AUDIBLE_TOP_RATED")
                }.isSuccess
            }
        }
        composeRule.onNodeWithTag(tag).performClick()
        val title = composeRule.activity.getString(R.string.chart_position, 2, "The Top Rated")
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithText(title).fetchSemanticsNodes().size == 1 }
        composeRule.onNodeWithText("The Bestseller", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Unrated chart entry", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_votes, 214)).assertExists()
        composeRule.onNodeWithText(title).performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.DiscoveryBookTags.RATING_ROW)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_native_rank, 2)).assertExists()
    }

    @Test
    fun aChartOutageKeepsTheLocalPopularLane() {
        seedFeed(listOf(book("listened", BookSource.YANDEX_BOOKS, listeners = 900)))
        // Two pending failures: a pre-test VM-init load (the activity launches
        // before the @Before reset) may consume one; the test body's own load
        // must still hit the outage. A failed fetch is never cached, so the
        // lane settles with local content only.
        FakeHolder.scriptedExternalCharts.pendingFailures = 2

        enableExternalCharts()

        // The local proof-bearing lane still renders.
        scrollToHomeLane("POPULAR")
        composeRule.awaitTag(listenedCard)
        composeRule.onNodeWithTag(chartBestCard).assertDoesNotExist()
        composeRule.onNodeWithTag(chartTopCard).assertDoesNotExist()
    }
}
