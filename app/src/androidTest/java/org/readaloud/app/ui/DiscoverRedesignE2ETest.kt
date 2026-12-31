// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalChart
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.awaitTagGone
import org.readaloud.app.ui.components.GENRE_LABEL_RES
import org.readaloud.app.ui.components.InterestSheetTags
import org.readaloud.app.ui.screens.discovery.DiscoverV2Tags
import org.readaloud.app.ui.screens.discovery.ShelfMeasure
import org.readaloud.app.ui.screens.discovery.ShelfSource
import org.readaloud.app.ui.screens.discovery.SourceChartsTags
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * P1 Discover redesign: persistent search field, A+C landing, canonical
 * category directory, Results action bar + FilterSheet, and the source-scoped
 * Popular / Top rated shelf + Top by source page.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DiscoverRedesignE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val cleanGraphRule = org.junit.rules.TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                FakeHolder.reset()
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Inject
    lateinit var profileStore: DiscoveryProfileStore

    @Before
    fun setup() {
        hiltRule.inject()
        runBlocking { profileStore.setChartsEnabled(true) }
    }

    private fun softKeyboardShown(): Boolean {
        val ui = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        val dump = android.os.ParcelFileDescriptor.AutoCloseInputStream(
            ui.executeShellCommand("dumpsys input_method"),
        ).bufferedReader().use { it.readText() }
        return dump.contains("mInputShown=true")
    }

    private fun goToDiscover() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.awaitTag(SearchTags.FIELD)
    }

    private fun scrollLandingTo(tag: String) {
        composeRule.waitUntil(timeoutMillis = 8_000) {
            runCatching {
                composeRule.onNodeWithTag(DiscoverV2Tags.LIST).performScrollToNode(hasTestTag(tag))
            }.isSuccess
        }
        composeRule.waitForIdle()
    }

    private fun seedGenreBooks(): List<Book> {
        val libriVox = (0 until 3).map { index ->
            Book(
                id = "genre-$index",
                source = BookSource.LIBRIVOX,
                title = "Genre Book $index",
                author = "Genre Author $index",
                coverUrl = "https://example.com/genre-$index.jpg",
                durationMs = (index + 1) * 3_600_000L,
            )
        }
        val akniga = libriVox.mapIndexed { index, book ->
            book.copy(
                id = "genre-akniga-$index",
                source = BookSource.AKNINGA,
                url = "https://akniga.org/book/genre-akniga-$index",
            )
        }
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to libriVox,
            BookSource.AKNINGA to akniga,
        )
        return libriVox
    }

    private fun seedPeopleSpotlights() {
        runBlocking { profileStore.setChartsEnabled(true) }
        val listings = (1..4).map { index ->
            ExternalListing(
                provider = ExternalProviderId.AUDIBLE,
                storefront = "US",
                listingId = "people-$index",
                title = "People Book $index",
                author = "Spotlight Author",
                narrator = "Spotlight Narrator",
                coverUrl = "https://example.com/people-$index.jpg",
                detailUrl = "https://www.audible.com/pd/people-$index",
                price = null,
                currency = null,
                rating = null,
                language = "en",
                releaseDate = java.time.LocalDate.of(2020, 1, 1),
            )
        }
        FakeHolder.scriptedExternalCharts.charts = listOf(
            ExternalChart(
                measure = PopularRanking.Measure.AUDIBLE_BESTSELLERS,
                listings = listings,
            ),
        )
    }

    @Test
    fun landingMountsPersistentSearchWithoutFocusOrIdleFeed() {
        goToDiscover()
        composeRule.waitForIdle()
        assertEquals("soft keyboard must not auto-open on landing entry", false, softKeyboardShown())
        composeRule.onNodeWithTag(SearchTags.OPEN).assertExists()
        for (suffix in listOf("CATEGORIES", "SERIES", "AUTHORS", "NARRATORS")) {
            composeRule.onNodeWithTag("${SearchTags.BROWSE_CARD}.$suffix").assertExists()
        }
        scrollLandingTo(SourceChartsTags.SHELF)
        composeRule.onNodeWithTag(SourceChartsTags.SHELF).assertExists()
        composeRule.onNodeWithTag(DiscoverV2Tags.LIST)
            .performScrollToNode(androidx.compose.ui.test.hasText("17 genres"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_INTENT).assertExists()
        composeRule.onNodeWithTag(SearchTags.SEARCH_FILTER).assertExists()
        composeRule.onNodeWithText("17 genres").assertExists()
        composeRule.onNodeWithText("In reading order").assertExists()
        composeRule.onNodeWithText("Find & follow").assertExists()
        composeRule.onNodeWithText("By performer").assertExists()
        for (removed in listOf("discover.picks", "discover.charts", "discover.releases")) {
            assertTrue(removed, composeRule.onAllNodesWithTag(removed).fetchSemanticsNodes().isEmpty())
        }
        for (absent in listOf(
            SearchTags.GENRE_CHIP_BAR,
            SearchTags.FOCUS_TAB_BAR,
            SearchTags.EXPAND_MODE_BAR,
            SearchTags.PARTIAL_BANNER,
            SearchTags.COVERAGE_NOTE,
            SearchTags.SCOPE_NOTE,
        )) {
            assertTrue(absent, composeRule.onAllNodesWithTag(absent).fetchSemanticsNodes().isEmpty())
        }
        assertTrue(
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun typingOnLandingEntersResultsAndBackRestoresLanding() {
        goToDiscover()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test Book")
        composeRule.awaitTag(SearchTags.FOCUS_TAB_BAR)
        for (tab in listOf("ALL", "BOOKS", "AUTHORS", "SERIES", "NARRATORS")) {
            composeRule.onNodeWithTag("${SearchTags.FOCUS_TAB}.$tab").assertExists()
        }
        assertTrue(
            composeRule.onAllNodesWithTag("${SearchTags.FOCUS_TAB}.GENRES")
                .fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithTag(SearchTags.FILTER_SOURCES).assertExists()
        composeRule.onNodeWithTag(SearchTags.SORT).assertExists()
        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).assertExists()
        composeRule.awaitTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.awaitTag(SearchTags.LANDING)
        assertTrue(composeRule.onAllNodesWithTag(SearchTags.FOCUS_TAB_BAR).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.search_hint_full), substring = true).assertExists()

        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("dune")
        composeRule.awaitTag(SearchTags.CLOSE)
        composeRule.onNodeWithTag(SearchTags.CLOSE).performClick()
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.search_hint_full), substring = true).assertExists()
    }

    @Test
    fun categoryDirectoryOpensCanonicalResultsAndBrowseCategoriesActionReturns() {
        goToDiscover()
        composeRule.onNodeWithTag("${SearchTags.BROWSE_CARD}.CATEGORIES").performClick()
        composeRule.awaitTag(SearchTags.CATEGORY_DIRECTORY)
        composeRule.onNodeWithTag("${SearchTags.CATEGORY_ITEM}.fantasy_scifi").performClick()

        composeRule.awaitTag("${SearchTags.CANONICAL_GENRE_CHIP}.fantasy_scifi")
        composeRule.onNodeWithTag("${SearchTags.CANONICAL_GENRE_CHIP}.fantasy_scifi")
            .assertIsSelected()
        assertTrue(composeRule.onAllNodesWithTag(SearchTags.FOCUS_TAB_BAR).fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithTag(SearchTags.FIELD).assertIsDisplayed()
        composeRule.awaitTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")

        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SHEET)
        composeRule.onNodeWithTag("search.browseCategoriesFromSheet")
            .performScrollTo().performClick()
        composeRule.awaitTag(SearchTags.CATEGORY_DIRECTORY)
    }

    @Test
    fun resultsActionBarSortSourcesAndExtendedFilterSheet() {
        goToDiscover()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("test")
        composeRule.awaitTag(SearchTags.FILTER_SOURCES)

        composeRule.onNodeWithTag(SearchTags.SORT).performClick()
        composeRule.awaitTag(SearchTags.SORT_DIALOG)
        composeRule.onNodeWithTag("${SearchTags.SORT_CHIP}.TITLE").performClick()
        composeRule.onNodeWithTag(SearchTags.SORT).assertIsSelected()

        composeRule.onNodeWithTag(SearchTags.FILTER_SOURCES).performClick()
        composeRule.awaitTag(SearchTags.SOURCE_DIALOG)
        composeRule.onNodeWithTag(SearchTags.SOURCE_RESET).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag(SearchTags.SOURCE_DIALOG).fetchSemanticsNodes().isEmpty()
        }

        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SHEET)
        assertTrue(
            composeRule.onAllNodesWithTag(SearchTags.SHELF_GENRE_CHIP).fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithTag("${SearchTags.LANGUAGE_TOGGLE}.all").performScrollTo().assertExists()
        composeRule.onNodeWithTag("${SearchTags.LANGUAGE_TOGGLE}.en").performScrollTo().assertExists()
        composeRule.onNodeWithTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED").performScrollTo().assertExists()
        composeRule.onNodeWithTag("search.browseCategoriesFromSheet").performScrollTo().assertExists()
        composeRule.onNodeWithTag(SearchTags.SHELF_DONE).performScrollTo().performClick()
    }

    @Test
    fun audibleShelfMeasureSwitchUsesCacheAndTopBySourceNavigationRoundTrips() {
        runBlocking { profileStore.setChartsEnabled(true) }
        FakeHolder.scriptedExternalCharts.seedSampleCharts()
        goToDiscover()
        scrollLandingTo(SourceChartsTags.SHELF)

        // Approved wireframe default: Top rated tab selected first on Audible.
        composeRule.awaitTag(SourceChartsTags.SHELF_LIST, timeoutMs = 8_000)
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag("charts.cover.B0TOPR001", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SourceChartsTags.MEASURE_TOP_RATED).assertIsSelected()
        composeRule.onNodeWithTag(SourceChartsTags.cardSourceTag(0), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(SourceChartsTags.cardRatingTag(0), useUnmergedTree = true).assertExists()
        val requestsAfterLoad = FakeHolder.scriptedExternalCharts.requests.size
        assertTrue(requestsAfterLoad > 0)

        // Switching to Popular projects cached pool: zero extra chart requests.
        composeRule.onNodeWithTag(SourceChartsTags.MEASURE_POPULAR).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("charts.cover.B0BEST001", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SourceChartsTags.MEASURE_POPULAR).assertIsSelected()
        assertEquals(requestsAfterLoad, FakeHolder.scriptedExternalCharts.requests.size)

        composeRule.onNodeWithTag(SourceChartsTags.SEE_ALL).performScrollTo().performClick()
        composeRule.awaitTag(SourceChartsTags.PAGE_LIST)
        composeRule.awaitTag(SourceChartsTags.rowTag(0))
        composeRule.onNodeWithTag(SourceChartsTags.METRIC_BUTTON).performClick()
        composeRule.awaitTag(SourceChartsTags.measureTab(ShelfMeasure.POPULAR))
        composeRule.onNodeWithTag(SourceChartsTags.measureTab(ShelfMeasure.POPULAR)).performClick()
        composeRule.awaitTag(SourceChartsTags.rowTag(0))
        composeRule.onNodeWithTag(SourceChartsTags.rowTag(0)).performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.DiscoveryBookTags.TITLE)
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(SourceChartsTags.PAGE_LIST)
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(SearchTags.LANDING)
    }

    private fun appleListing(id: String, title: String, score: Double, votes: Int) = ExternalListing(
        provider = ExternalProviderId.APPLE_BOOKS,
        storefront = "US",
        listingId = id,
        title = title,
        author = "Apple Author",
        narrator = null,
        coverUrl = null,
        detailUrl = "https://books.apple.com/us/book/$id",
        price = null,
        currency = null,
        rating = AttributedRating("Apple Books", score, 5.0, votes, RatingScope.RECORDING),
        language = "en",
    )

    @Test
    fun appleShelfTopRatedFiltersLowVotesAndLitresFeedOptInWorks() {
        val ratingsCalls = AtomicInteger(0)
        FakeHolder.scriptedExternalCharts.ratings = { provider, market ->
            if (provider == ExternalProviderId.APPLE_BOOKS) {
                ratingsCalls.incrementAndGet()
                listOf(
                    appleListing("a_low", "Few Votes Five", 5.0, 3),
                    appleListing("a_high", "Crowd Favorite", 4.8, 4000),
                ).map { it.copy(storefront = market) }
            } else {
                emptyList()
            }
        }
        FakeHolder.bookRepository.popularFreeFeedPages = mapOf(
            0 to SourcePage(
                books = listOf(
                    Book(id = "zFeed", source = BookSource.LITRES, title = "Z Feed First", author = "L Author", rating = 4.9, ratingCount = 500),
                    Book(id = "aFeed", source = BookSource.LITRES, title = "A Feed Second", author = "L Author", rating = 4.5, ratingCount = 500),
                ),
                fullPage = false,
            ),
        )
        FakeHolder.settingsRepository.state.value = FakeHolder.settingsRepository.state.value.copy(
            enabledSources = listOf(BookSource.LITRES.name),
            discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT,
        )

        goToDiscover()
        composeRule.onNodeWithTag(SourceChartsTags.SOURCE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(SourceChartsTags.sourceOption(ShelfSource.APPLE)).performClick()
        composeRule.onNodeWithTag(SourceChartsTags.MEASURE_POPULAR).performScrollTo().performClick()

        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag("charts.cover.a_low", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val callsAfterAppleLoad = ratingsCalls.get()
        assertTrue(callsAfterAppleLoad >= 1)
        val lowLeft = composeRule.onNodeWithText("Few Votes Five").fetchSemanticsNode().boundsInRoot.left
        val highLeft = composeRule.onNodeWithText("Crowd Favorite").fetchSemanticsNode().boundsInRoot.left
        assertTrue("Apple Popular keeps native order", lowLeft < highLeft)
        // Rating is displayed on Popular too, even for an item with only 3 votes.
        composeRule.onNodeWithText("5.0 (3)", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("4.8 (4k)", useUnmergedTree = true).assertExists()

        composeRule.onNodeWithTag(SourceChartsTags.MEASURE_TOP_RATED).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("charts.cover.a_low", useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithText("Crowd Favorite").assertExists()
        composeRule.onNodeWithTag(SourceChartsTags.MEASURE_POPULAR).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("charts.cover.a_low", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("measure toggle must not refetch Apple", callsAfterAppleLoad, ratingsCalls.get())

        composeRule.onNodeWithTag(SourceChartsTags.SOURCE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(SourceChartsTags.sourceOption(ShelfSource.LITRES)).performClick()
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag("charts.cover.rec.LITRES.zFeed", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val zLeft = composeRule.onNodeWithText("Z Feed First").fetchSemanticsNode().boundsInRoot.left
        val aLeft = composeRule.onNodeWithText("A Feed Second").fetchSemanticsNode().boundsInRoot.left
        assertTrue("Litres Popular keeps feed order", zLeft < aLeft)
    }

    @Test
    fun ratingsShowInSearchResultsRegardlessOfVoteCount() {
        val lowVote = Book(
            id = "ratedLow", source = BookSource.LIBRIVOX, title = "Rated Low Vote Book",
            author = "Author R", rating = 4.7, ratingCount = 4,
        )
        val placeholder = Book(
            id = "zeroPlaceholder", source = BookSource.LIBRIVOX, title = "Unrated Zero Book",
            author = "Author Z", rating = 0.0, ratingCount = 0,
        )
        FakeHolder.bookRepository.perSourceSearch = mapOf(BookSource.LIBRIVOX to listOf(lowVote, placeholder))
        FakeHolder.settingsRepository.state.value = FakeHolder.settingsRepository.state.value.copy(
            enabledSources = listOf(BookSource.LIBRIVOX.name),
        )

        goToDiscover()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Book")
        composeRule.awaitTag("${SearchTags.RESULT_ROW}.LIBRIVOX.ratedLow")

        composeRule.onNodeWithTag("${SearchTags.ROW_RATING}.LIBRIVOX.ratedLow", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("4.7", substring = true, useUnmergedTree = true).assertExists()
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("${SearchTags.ROW_RATING}.LIBRIVOX.zeroPlaceholder", useUnmergedTree = true)
                .fetchSemanticsNodes().size,
        )
        assertEquals(
            0,
            composeRule.onAllNodesWithText("★ 0.0", substring = true, useUnmergedTree = true)
                .fetchSemanticsNodes().size,
        )
    }

    @Test
    fun phaseALandingScrollsThroughModulesAndPinnedSearchStaysVisible() {
        goToDiscover()
        for (tag in listOf(
            DiscoverV2Tags.MODULE_CHARTS_GLANCE,
            DiscoverV2Tags.MODULE_MOSAICS,
            DiscoverV2Tags.MODULE_NEW_RELEASES,
        )) {
            scrollLandingTo(tag)
            composeRule.onNodeWithTag(tag).assertExists()
        }
        composeRule.onNodeWithTag(SearchTags.FIELD).assertIsDisplayed()
        scrollLandingTo(SourceChartsTags.SHELF)
        composeRule.onAllNodesWithTag(SourceChartsTags.SHELF).assertCountEquals(1)
    }

    @Test
    fun chartsAtAGlanceTabsSwapInPlaceWithIdenticalCardHeight() {
        runBlocking { profileStore.setChartsEnabled(true) }
        FakeHolder.scriptedExternalCharts.seedSampleCharts()
        FakeHolder.scriptedExternalCharts.ratings = { provider, market ->
            if (provider == ExternalProviderId.APPLE_BOOKS) {
                (1..5).map { index ->
                    appleListing("glance-$index", "Glance Book $index", 4.5, 100 + index)
                        .copy(storefront = market)
                }
            } else {
                emptyList()
            }
        }
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_CHARTS_GLANCE)
        composeRule.awaitTag(DiscoverV2Tags.CHARTS_GLANCE_CARD)
        val initialHeight = composeRule.onNodeWithTag(DiscoverV2Tags.CHARTS_GLANCE_CARD)
            .fetchSemanticsNode().boundsInRoot.height

        composeRule.onNodeWithTag(DiscoverV2Tags.chartsTab(ShelfSource.APPLE.key)).performClick()
        composeRule.waitForIdle()
        val appleHeight = composeRule.onNodeWithTag(DiscoverV2Tags.CHARTS_GLANCE_CARD)
            .fetchSemanticsNode().boundsInRoot.height
        assertEquals(initialHeight, appleHeight, 0.0f)

        composeRule.onNodeWithTag(DiscoverV2Tags.chartsTab(ShelfSource.AUDIBLE.key)).performClick()
        composeRule.waitForIdle()
        val audibleHeight = composeRule.onNodeWithTag(DiscoverV2Tags.CHARTS_GLANCE_CARD)
            .fetchSemanticsNode().boundsInRoot.height
        assertEquals(initialHeight, audibleHeight, 0.0f)

        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_CHARTS_GLANCE).performClick()
        composeRule.awaitTag(SourceChartsTags.INFO_BUTTON)
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.awaitTag(SearchTags.LANDING)
    }

    @Test
    fun newReleaseAndGenreSeeAllReturnToLandingAtSameScrollWithoutActiveFilterRow() {
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_NEW_RELEASES)
        composeRule.waitUntil(timeoutMillis = 8_000) {
            composeRule.onAllNodesWithTag(DiscoverV2Tags.SEE_ALL_NEW_RELEASES)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val pillTop = composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL)
            .fetchSemanticsNode().boundsInRoot.top
        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_NEW_RELEASES).performClick()
        composeRule.onNodeWithTag(SearchTags.LANDING).assertDoesNotExist()
        composeRule.awaitTag(SearchTags.FILTER_SOURCES)

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.awaitTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL)
        composeRule.onAllNodesWithTag("search.clearActiveFilters").assertCountEquals(0)
        val restoredPillTop = composeRule.onNodeWithTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL)
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue(kotlin.math.abs(restoredPillTop - pillTop) <= 2.0f)

        scrollLandingTo(DiscoverV2Tags.MODULE_INTENT)
        composeRule.onNodeWithTag(DiscoverV2Tags.intentTile("drama"))
            .performScrollTo().performClick()
        composeRule.awaitTag(SearchTags.FILTER_SOURCES)
        composeRule.onNodeWithTag(SearchTags.LANDING).assertDoesNotExist()
        composeRule.onNodeWithText("2 sources support", substring = true).assertExists()
        composeRule.onNodeWithText("LibriVox, Akniga", substring = true).assertExists()
        composeRule.onAllNodesWithTag(SearchTags.COVERAGE_NOTE).assertCountEquals(0)

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.onAllNodesWithTag("search.clearActiveFilters").assertCountEquals(0)
    }

    @Test
    fun underTwoHoursTileOpensDurationResults() {
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_INTENT)
        composeRule.onNodeWithTag(DiscoverV2Tags.intentTile("under2h"))
            .performScrollTo().performClick()
        composeRule.onNodeWithTag(SearchTags.LANDING).assertDoesNotExist()
        composeRule.awaitTag(SearchTags.FILTER_SOURCES)
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.awaitTag(SearchTags.LANDING)
    }

    @Test
    fun genrePersonalizeSheetSaveAndDismiss() {
        seedGenreBooks()
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_GENRE)
        composeRule.onNodeWithTag(DiscoverV2Tags.PERSONALIZE_GENRE).assertIsDisplayed()
        val coldHeight = composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_GENRE)
            .fetchSemanticsNode().boundsInRoot.height / composeRule.density.density
        assertEquals(326.0f, coldHeight, 2.0f)
        composeRule.onAllNodesWithTag(DiscoverV2Tags.PERSONALIZE_GENRE).assertCountEquals(1)
        val originalInterests = FakeHolder.settingsRepository.state.value.discoveryInterestGenreIds

        composeRule.onNodeWithTag(DiscoverV2Tags.PERSONALIZE_GENRE).performClick()
        composeRule.awaitTag(InterestSheetTags.SHEET)
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.awaitTagGone(InterestSheetTags.SHEET)
        composeRule.onAllNodesWithTag(InterestSheetTags.SHEET).assertCountEquals(0)
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.awaitTag(DiscoverV2Tags.MODULE_GENRE)
        composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_GENRE).assertExists()
        composeRule.onAllNodesWithTag(DiscoverV2Tags.PERSONALIZE_GENRE).assertCountEquals(1)
        assertEquals(originalInterests, FakeHolder.settingsRepository.state.value.discoveryInterestGenreIds)

        composeRule.onNodeWithTag(DiscoverV2Tags.PERSONALIZE_GENRE).performClick()
        composeRule.awaitTag(InterestSheetTags.SHEET)
        val historyLabel = composeRule.activity.getString(GENRE_LABEL_RES.getValue("history"))
        composeRule.onNodeWithTag(InterestSheetTags.CHIP + ".history").performScrollTo().performClick()
        composeRule.onNodeWithText(historyLabel).assertExists()
        // No text field was opened in this journey, so the IME cannot cover Save.
        composeRule.onNodeWithTag(InterestSheetTags.SAVE).performScrollTo().performClick()
        composeRule.awaitTagGone(InterestSheetTags.SHEET)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            FakeHolder.settingsRepository.state.value.discoveryInterestGenreIds == listOf("history")
        }
        scrollLandingTo(DiscoverV2Tags.MODULE_GENRE)
        composeRule.onNodeWithText(historyLabel).assertExists()
        val warmHeight = composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_GENRE)
            .fetchSemanticsNode().boundsInRoot.height / composeRule.density.density
        assertEquals(308.0f, warmHeight, 2.0f)
        composeRule.onAllNodesWithTag(DiscoverV2Tags.PERSONALIZE_GENRE).assertCountEquals(1)
        composeRule.onNodeWithTag(SearchTags.LANDING).assertExists()
    }

    @Test
    fun genreSeeAllOpensResultsAndBackRestoresLandingWithoutFilterSummary() {
        val seeded = seedGenreBooks()
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_GENRE)
        composeRule.awaitTag(
            DiscoverV2Tags.cardTag("genre", "${seeded.first().source.name}:${seeded.first().id}"),
        )
        scrollLandingTo(DiscoverV2Tags.SEE_ALL_GENRE)
        val seeAllTop = composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_GENRE)
            .fetchSemanticsNode().boundsInRoot.top

        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_GENRE).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SOURCES)
        composeRule.onNodeWithTag(SearchTags.LANDING).assertDoesNotExist()
        composeRule.awaitTag("${SearchTags.CANONICAL_GENRE_CHIP}.fantasy_scifi")

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.awaitTag(DiscoverV2Tags.SEE_ALL_GENRE)
        composeRule.onAllNodesWithTag("search.clearActiveFilters").assertCountEquals(0)
        val restoredTop = composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_GENRE)
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue(kotlin.math.abs(restoredTop - seeAllTop) <= 2.0f)
    }

    @Test
    fun zeroSourcesLandingHidesFeedShelfAndMakesZeroPoolRequests() {
        FakeHolder.scriptedExternalCharts.seedSampleCharts()
        FakeHolder.settingsRepository.state.value = AppSettings(
            enabledSources = listOf(BookSource.ABS_SERVER.name),
        )
        goToDiscover()
        composeRule.awaitTag(SearchTags.NO_SOURCES)
        composeRule.onNodeWithTag(SearchTags.MANAGE_SOURCES).assertExists()
        composeRule.onAllNodesWithTag(SourceChartsTags.SHELF).assertCountEquals(0)
        composeRule.onAllNodesWithTag(DiscoverV2Tags.MODULE_CHARTS_GLANCE).assertCountEquals(0)
        composeRule.onAllNodesWithTag(DiscoverV2Tags.MODULE_NEW_RELEASES).assertCountEquals(0)
        composeRule.waitForIdle()
        val requests = FakeHolder.scriptedExternalCharts.requests.size
        Thread.sleep(1_000)
        composeRule.waitForIdle()
        assertEquals(requests, FakeHolder.scriptedExternalCharts.requests.size)

        composeRule.runOnUiThread {
            composeRule.activity.searchViewModel.openWith(privateOrigin = true)
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(DiscoverV2Tags.LIST).assertCountEquals(0)
        composeRule.onAllNodesWithTag(SearchTags.LANDING).assertCountEquals(0)
    }

    @Test
    fun filterSheetLanguageChoicePersistsAcrossSheetReopen() {
        goToDiscover()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("test")
        composeRule.awaitTag(SearchTags.FILTER_ADVANCED)
        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SHEET)
        composeRule.onNodeWithTag("${SearchTags.LANGUAGE_TOGGLE}.all").performScrollTo().performClick()
        composeRule.onNodeWithTag("${SearchTags.LANGUAGE_TOGGLE}.all").assertIsSelected()
        composeRule.onNodeWithTag(SearchTags.SHELF_DONE).performScrollTo().performClick()

        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SHEET)
        composeRule.onNodeWithTag("${SearchTags.LANGUAGE_TOGGLE}.all").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag(SearchTags.SHELF_DONE).performScrollTo().performClick()
    }

    @Test
    fun directoryLinkOpensEntityBrowseAndKindChipsSwitchInPlaceAndBackReturnsToLanding() {
        seedPeopleSpotlights()
        goToDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_PEOPLE)
        composeRule.onNodeWithTag(DiscoverV2Tags.PEOPLE_DIRECTORY).performClick()

        composeRule.awaitTag(SearchTags.ENTITY_BROWSE_PAGE)
        composeRule.onNodeWithTag(SearchTags.ENTITY_KIND_SWITCHER).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.entity_title_author_browse)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.entity_placeholder_author)).assertExists()
        composeRule.onNodeWithTag(SearchTags.entityKindChip("AUTHORS")).assertIsSelected()

        composeRule.onNodeWithTag(SearchTags.entityKindChip("NARRATORS")).performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.entity_title_narrator_browse)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.entity_placeholder_narrator)).assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.entity_title_author_browse)).assertDoesNotExist()
        composeRule.onNodeWithTag(SearchTags.entityKindChip("NARRATORS")).assertIsSelected()

        composeRule.onNodeWithTag(SearchTags.entityKindChip("SERIES")).performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.entity_title_series_browse)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.entity_placeholder_series)).assertExists()
        composeRule.onNodeWithTag(SearchTags.entityKindChip("SERIES")).assertIsSelected()

        composeRule.onNodeWithTag(SearchTags.entityKindChip("AUTHORS")).performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.entity_title_author_browse)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.entity_placeholder_author)).assertExists()
        composeRule.onNodeWithTag(SearchTags.entityKindChip("AUTHORS")).assertIsSelected()

        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.onAllNodesWithTag(SearchTags.ENTITY_BROWSE_PAGE).assertCountEquals(0)
    }

    @Test
    fun personCardOpensCatalogueResultsWithoutExternalStoreSearchAndBackReturnsToLanding() {
        seedPeopleSpotlights()
        goToDiscover()
        val externalRequestsBefore = FakeHolder.scriptedExternalCatalog.requests.size
        scrollLandingTo(DiscoverV2Tags.MODULE_PEOPLE)
        composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.discover_v2_people_find))
            .assertCountEquals(2)
        val cardTag = DiscoverV2Tags.cardTag("people", "AUTHOR_Spotlight Author")
        composeRule.onNodeWithTag(cardTag).assertIsDisplayed()

        composeRule.onNodeWithTag(cardTag).performClick()

        composeRule.awaitTag(SearchTags.RESULTS_DETAILS)
        composeRule.onNodeWithTag(SearchTags.LANDING).assertDoesNotExist()
        composeRule.onNodeWithTag(SearchTags.FIELD).assertExists()
        composeRule.waitForIdle()
        assertEquals(externalRequestsBefore, FakeHolder.scriptedExternalCatalog.requests.size)

        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(SearchTags.LANDING)
        composeRule.awaitTag(DiscoverV2Tags.MODULE_PEOPLE)
        assertEquals(externalRequestsBefore, FakeHolder.scriptedExternalCatalog.requests.size)
    }
}
