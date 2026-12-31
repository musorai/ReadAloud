// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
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
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RatingScope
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
                if (description.methodName == "topRatedProfileUsesShrinkageScoreWithVoteTieBreak") {
                    val repo = FakeHolder.scriptedExternalCharts
                    repo.ratings = { provider, market ->
                        val book = provider == ExternalProviderId.GOODREADS
                        listOf(repo.charts.last().listings.last().copy(
                            provider = provider, listingId = if (book) "31" else "32",
                            title = if (book) "Goodreads favourite" else "Apple favourite",
                            storefront = if (book) "GLOBAL" else market,
                            narrator = null, detailUrl = if (book) "https://www.goodreads.com/book/show/31"
                                else "https://books.apple.com/gb/audiobook/id32",
                            rating = AttributedRating(provider.displayName, if (book) 4.6 else 5.0, 5.0, if (book) 10000 else 100,
                                if (book) RatingScope.WORK else RatingScope.RECORDING),
                        ))
                    }
                }
                if (description.methodName == "aChartOutageKeepsTheLocalPopularLane") {
                    FakeHolder.scriptedExternalCharts.pendingFailures = 2
                }
                if (description.methodName == "chartSeriesOpensSelectedVolumeAndReturns") {
                    val repo = FakeHolder.scriptedExternalCharts
                    val origin = repo.charts.first().listings.first().copy(series = listOf(
                        org.readaloud.app.domain.model.ListingSeries("B00PG20IJ0", "Rivers of London", "1"),
                        org.readaloud.app.domain.model.ListingSeries("B00PG20IJ1", "Rivers of London", "1"),
                    ))
                    repo.charts = listOf(repo.charts.first().copy(listings = listOf(origin)))
                    FakeHolder.scriptedExternalCatalog.listings = listOf(origin, origin.copy(
                        title = "Another volume", listingId = "B000NEXT01",
                        series = listOf(origin.series.first().copy(position = "2")),
                    ))
                }
                if (description.methodName == "bestsellersKeepNativeReleasedOrderAndSourcePositionInDetail") {
                    val repository = FakeHolder.scriptedExternalCharts
                    val unrated = repository.charts.last().listings.first()
                    repository.charts = repository.charts.map { chart ->
                        if (chart.measure == org.readaloud.app.domain.model.PopularRanking.Measure.AUDIBLE_BESTSELLERS) {
                            val base = chart.listings.single()
                            fun rated(id: String, votes: Int) = base.copy(listingId = id, title = id,
                                rating = AttributedRating("Audible", 5.0, 5.0, votes, RatingScope.RECORDING))
                            chart.copy(listings = listOf(
                                unrated.copy(rating = null),
                                rated("Preorder", 50000).copy(releaseDate = java.time.LocalDate.of(2099, 1, 1)),
                                base, rated("Small", 100), rated("Large", 10000),
                            ))
                        } else chart
                    }
                }
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @javax.inject.Inject lateinit var store: org.readaloud.app.data.local.prefs.DiscoveryProfileStore

    @org.junit.Before
    fun pinInitialProfiles() {
        hiltRule.inject()
        kotlinx.coroutines.runBlocking { store.editProfiles { org.readaloud.app.domain.model.DiscoveryProfiles.initial() } }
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

    private fun pinBestsellers() {
        kotlinx.coroutines.runBlocking {
            store.editProfiles { profiles ->
                val best = profiles.profiles.single { it.id == "default-bestsellers" }
                profiles.edited(best.copy(access = org.readaloud.app.domain.model.ProfileAccess.INCLUDE_EXTERNAL), true)
            }
        }
        scrollToHomeLane("DISCOVERY_PROFILE:default-bestsellers")
    }

    @org.junit.After
    fun restoreProfiles() = kotlinx.coroutines.runBlocking {
        store.editProfiles { org.readaloud.app.domain.model.DiscoveryProfiles.initial() }
    }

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
        scrollToHomeLane("POPULAR:YANDEX_BOOKS:LISTENERS")
        composeRule.awaitTag(listenedCard)
        scrollToHomeLane("POPULAR:AKNINGA:RATING")
        composeRule.awaitTag(ratedCard)
        composeRule.onNodeWithTag(unprovedCard).assertDoesNotExist()
    }

    @Test
    fun popularHidesWhenNothingCarriesPublishedProof() {
        seedFeed(listOf(book("unp1", BookSource.LIBRIVOX), book("unp2", BookSource.AKNINGA)))
        scrollToHomeLane("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.DISCOVERY_PROFILE.default-balanced")
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${HomeTags.SHELF_SECTION}.POPULAR")
                .fetchSemanticsNodes().isEmpty()
        }
    }

    // --- Provider-published chart rows (English popularity, Audible charts) ---

    private val chartBestCard = "${HomeTags.CARD}.DISCOVERY_PROFILE.default-bestsellers.EXT.AUDIBLE.B0BEST001"
    private val chartTopCard = "${HomeTags.CARD}.DISCOVERY_PROFILE.default-top_rated.EXT.AUDIBLE.B0TOPR001"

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
    fun pinnedChartsKeepSourceLabelsAndRatings() {
        seedFeed(
            listOf(
                book("listened", BookSource.YANDEX_BOOKS, listeners = 914_000),
            ),
        )
        val searchesBefore = FakeHolder.scriptedExternalCatalog.requests.size

        enableExternalCharts()

        scrollToHomeLane("POPULAR:YANDEX_BOOKS:LISTENERS")
        composeRule.awaitTag(listenedCard)
        pinBestsellers()
        composeRule.awaitTag(chartBestCard)
        composeRule.onNode(hasTestTag(chartBestCard) and hasText("Audible")).assertExists()
        composeRule.onAllNodesWithText(
            String.format("★ %.1f", 4.7) + " · " + String.format("%,d", 8321),
        ).fetchSemanticsNodes().also { assertTrue(it.isNotEmpty()) }
        scrollToHomeLane("DISCOVERY_PROFILE:default-top_rated")
        composeRule.awaitTag(chartTopCard)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.profile_top_rated)).assertExists()

        // Privacy: chart fetches are QUERY-LESS (no query parameter exists on
        // the chart surface). No SEARCH request fired from the Home path.
        assertEquals(searchesBefore, FakeHolder.scriptedExternalCatalog.requests.size)
    }

    @Test
    fun chartCardOpensTheSharedBookView() {
        seedFeed(listOf(book("unp", BookSource.LIBRIVOX)))
        enableExternalCharts()

        pinBestsellers()
        composeRule.awaitTag(chartBestCard)
        // The badge is a separate action on the lower right of the cover.
        composeRule.onNodeWithText("★ %.1f · %,d".format(4.7, 8321)).performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_votes, 8321)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.common_ok)).performClick()
        composeRule.onNodeWithTag(chartBestCard).performTouchInput {
            click(androidx.compose.ui.geometry.Offset(centerX, centerX))
        }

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
        scrollToHomeLane("POPULAR:AKNINGA:RATING")
        composeRule.onNodeWithTag("${HomeTags.SEE_ALL}.POPULAR").performClick()
        composeRule.awaitTag("shelfList.row.AKNINGA.rated")
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_votes, 900)).assertExists()
    }

    @Test
    fun topRatedSeeAllOpensRecordingEvidence() {
        scrollToHomeLane("DISCOVERY_PROFILE:default-top_rated")
        composeRule.awaitTag(chartTopCard)
        composeRule.onNodeWithTag("${HomeTags.SEE_ALL}.DISCOVERY_PROFILE.default-top_rated").performClick()
        composeRule.awaitTag("picks.result")
        composeRule.onNodeWithText("The Bestseller", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Unrated chart entry", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_votes, 214)).performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.rating_recording_scope)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.common_ok)).performClick()
        composeRule.onNodeWithText("The Top Rated").performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.DiscoveryBookTags.RATING_ROW)
    }

    @Test
    fun topRatedProfileUsesShrinkageScoreWithVoteTieBreak() {
        scrollToHomeLane("DISCOVERY_PROFILE:default-top_rated")
        val goodreads = "${HomeTags.CARD}.DISCOVERY_PROFILE.default-top_rated.EXT.GOODREADS.31"
        composeRule.awaitTag(goodreads)
        composeRule.onNodeWithTag("ratings.APPLE_BOOKS").assertDoesNotExist()
        composeRule.onNodeWithTag("ratings.all").assertDoesNotExist()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.profile_incomplete)).assertDoesNotExist()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.card_check)).assertDoesNotExist()
        composeRule.onNodeWithTag("${HomeTags.SEE_ALL}.DISCOVERY_PROFILE.default-top_rated").performClick()
        composeRule.awaitTag("ratings.all")
        composeRule.onNodeWithTag("ratings.APPLE_BOOKS").performClick()
        composeRule.onNodeWithText("Apple favourite").assertExists()
        composeRule.onNodeWithText("Goodreads favourite").assertDoesNotExist()
        composeRule.onNodeWithTag("ratings.all").performClick()
        composeRule.waitUntil(8000) { composeRule.onAllNodesWithText("Goodreads favourite").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Audible (1)").assertExists()
        composeRule.onNodeWithText("Apple Books (1)").assertExists()
        composeRule.onNodeWithText("Goodreads (1)").assertExists()
        // Fixed prior C = 4.5, m = 25: Audible 4.95/214 -> ~4.902, Apple 5.0/100 -> 4.90,
        // Goodreads 4.6/10000 -> ~4.601. Audience size lifts Audible past 5.0/100 without
        // letting Goodreads' raw vote total dominate its 4.6 score.
        val first = composeRule.onNodeWithText("The Top Rated").fetchSemanticsNode().boundsInRoot.top
        val second = composeRule.onNodeWithText("Apple favourite").fetchSemanticsNode().boundsInRoot.top
        val third = composeRule.onNodeWithText("Goodreads favourite").fetchSemanticsNode().boundsInRoot.top
        assertTrue(first < second && second < third)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_votes, 10000)).assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_votes, 100)).assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.rating_work_scope)).assertExists()
        // On compact screens the merged row's centre can hit the rating's own action.
        composeRule.onNodeWithText("Goodreads favourite", useUnmergedTree = true)
            .assertIsDisplayed().performTouchInput { click() }
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.DiscoveryBookTags.RATING_ROW)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.rating_work_scope)).assertExists()
    }

    @Test
    fun chartSeriesOpensSelectedVolumeAndReturns() {
        pinBestsellers()
        composeRule.awaitTag(chartBestCard)
        composeRule.onNodeWithTag("series.link").assertDoesNotExist()
        composeRule.onNodeWithTag("feedback.listing:AUDIBLE:US:B0BEST001").performClick()
        composeRule.awaitTag("series.link")
        composeRule.onNodeWithTag("series.link").performClick()
        val selected = composeRule.activity.getString(R.string.series_selected_origin)
        composeRule.waitUntil(8000) { composeRule.onAllNodesWithText(selected).fetchSemanticsNodes().size == 1 }
        composeRule.onNodeWithText("2 · Another volume").performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.DiscoveryBookTags.TITLE)
        composeRule.onNodeWithText("Another volume").assertExists()
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.onNodeWithText(selected).assertExists()
    }

    @Test
    fun discoverStillShowsTheBestsellerChartWithCoversWhenUnpinned() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.discovery.DiscoverV2Tags.LIST)
            .performScrollToKey("source_shelf")
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.SourceChartsTags.SEE_ALL)
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.discovery.SourceChartsTags.SEE_ALL).performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.SourceChartsTags.INFO_BUTTON)
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.discovery.SourceChartsTags.INFO_BUTTON).performClick()
        composeRule.awaitTag("discover.charts")
        composeRule.onNodeWithTag("discover.charts").performClick()
        composeRule.waitUntil(5000) {
            composeRule.onAllNodesWithTag("charts.cover.B0BEST001", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("charts.cover.B0BEST001", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("The Bestseller").assertIsDisplayed()
    }

    @Test
    fun bestsellersKeepNativeReleasedOrderAndSourcePositionInDetail() {
        pinBestsellers()
        val card = "${HomeTags.CARD}.DISCOVERY_PROFILE.default-bestsellers.EXT.AUDIBLE"
        composeRule.awaitTag("$card.Small")
        composeRule.onNodeWithTag("$card.Preorder").assertDoesNotExist()
        composeRule.onNodeWithTag("${HomeTags.SEE_ALL}.DISCOVERY_PROFILE.default-bestsellers").performClick()
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithText("Large").fetchSemanticsNodes().size == 1 }
        composeRule.onNodeWithText("Unrated chart entry").assertIsDisplayed()
        composeRule.onNodeWithText("Preorder").assertDoesNotExist()
        val titles = listOf("Unrated chart entry", "The Bestseller", "Small", "Large")
        val positions = titles.map { composeRule.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(positions.zipWithNext().all { (a, b) -> a < b })
        composeRule.onNodeWithText("Large", useUnmergedTree = true).performTouchInput { click() }
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.DiscoveryBookTags.RATING_ROW)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.chart_native_rank, 5)).assertExists()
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
        scrollToHomeLane("POPULAR:YANDEX_BOOKS:LISTENERS")
        composeRule.awaitTag(listenedCard)
        composeRule.onNodeWithTag(chartBestCard).assertDoesNotExist()
        composeRule.onNodeWithTag(chartTopCard).assertDoesNotExist()
    }

    @Test
    fun litresPopularFreeFeedShelfKeepsFeedOrderAndSeeAll() {
        val zFirst = book("zFirst", BookSource.LITRES)
        val aSecond = book("aSecond", BookSource.LITRES)
        FakeHolder.bookRepository.popularFreeFeedPages = mapOf(
            0 to org.readaloud.app.domain.model.SourcePage(books = listOf(zFirst, aSecond), fullPage = false),
        )
        FakeHolder.settingsRepository.state.value = FakeHolder.settingsRepository.state.value.copy(
            enabledSources = listOf(BookSource.LITRES.name),
            discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT,
        )

        scrollToHomeLane("POPULAR:LITRES:FEED_POPULARITY")
        composeRule.awaitTag("${HomeTags.CARD}.POPULAR.LITRES.zFirst")
        composeRule.waitUntil(8_000) {
            composeRule.onAllNodesWithTag("${HomeTags.SEE_ALL}.POPULAR").fetchSemanticsNodes().size == 1
        }
        composeRule.onNodeWithTag("${HomeTags.SEE_ALL}.POPULAR").performClick()
        val rowPrefix = org.readaloud.app.ui.screens.shelflist.ShelfListTags.ROW
        composeRule.awaitTag("$rowPrefix.LITRES.zFirst")
        composeRule.awaitTag("$rowPrefix.LITRES.aSecond")
        val firstTop = composeRule.onNodeWithTag("$rowPrefix.LITRES.zFirst").fetchSemanticsNode().boundsInRoot.top
        val secondTop = composeRule.onNodeWithTag("$rowPrefix.LITRES.aSecond").fetchSemanticsNode().boundsInRoot.top
        assertTrue(firstTop < secondTop)
    }
}
