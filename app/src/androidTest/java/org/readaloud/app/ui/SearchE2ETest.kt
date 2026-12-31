// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertTrue
import org.junit.Before
import javax.inject.Inject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.awaitTagGone
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * E2E: search screen controls against fakes (plan Phase 7, search rows).
 * Search is no longer the start destination - tests switch to it via the tab.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class SearchE2ETest {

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
    lateinit var profileStore: org.readaloud.app.data.local.prefs.DiscoveryProfileStore

    @Before
    fun setup() {
        hiltRule.inject()
        FakeHolder.reset()
        kotlinx.coroutines.runBlocking { profileStore.setChartsEnabled(true) }
    }

    private fun goToSearch() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
    }


    private fun openSearchField() {
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
    }

    @Test
    fun showsDiscoverLandingWithoutIdleFeed() {
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.LANDING).assertExists()
        composeRule.onNodeWithTag(SearchTags.FIELD).assertExists()
        composeRule.onNodeWithTag("${SearchTags.BROWSE_CARD}.CATEGORIES").assertExists()
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.discovery.DiscoverV2Tags.LIST)
            .performScrollToNode(
                hasTestTag(org.readaloud.app.ui.screens.discovery.SourceChartsTags.SHELF),
            )
        composeRule.onNodeWithTag(
            org.readaloud.app.ui.screens.discovery.SourceChartsTags.SHELF,
        ).assertExists()
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.discovery.DiscoverV2Tags.LIST)
            .performScrollToNode(
                hasTestTag(org.readaloud.app.ui.screens.discovery.DiscoverV2Tags.MODULE_INTENT),
            )
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.discovery.DiscoverV2Tags.MODULE_INTENT)
            .assertExists()
        assertTrue(composeRule.onAllNodesWithTag(SearchTags.GENRE_CHIP_BAR).fetchSemanticsNodes().isEmpty())
        assertTrue(
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun typingFiltersResults() {
        goToSearch()
        openSearchField()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test Book")
        composeRule.onNodeWithText("Test Book One").assertExists()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.lastSearchQuery?.query == "Test Book"
        }
    }

    @Test
    fun sourceFacetDialogTogglesAndResets() {
        // The mandatory source dropdown is retired (unified catalogue design
        // 4.1): the optional source facet is a chip + dialog, visible and
        // resettable, and scopes transiently without touching settings.
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        composeRule.awaitTag(SearchTags.FILTER_SOURCES)
        composeRule.onNodeWithTag(SearchTags.FILTER_SOURCES).performClick()
        composeRule.awaitTag(SearchTags.SOURCE_DIALOG)
        composeRule.onNodeWithTag("${SearchTags.SOURCE_TOGGLE}.LIBRIVOX").assertExists()
        composeRule.onNodeWithTag("${SearchTags.SOURCE_TOGGLE}.AKNINGA").performClick()
        // Three sources are enabled by default (the unconfigured server is not
        // eligible); unchecking one narrows the transient scope to two.
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithText("2 sources").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SearchTags.SOURCE_RESET).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithText("All sources").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun zeroSourcesShowsManageSourcesNotice() {
        // Design 4.3: with no eligible source, the screen explains instead of
        // querying or spinning forever.
        FakeHolder.settingsRepository.state.value = AppSettings(
            // Only the server source is "enabled", and it is not configured,
            // so nothing is discovery-eligible.
            enabledSources = listOf("ABS_SERVER"),
        )
        goToSearch()
        composeRule.awaitTag(SearchTags.NO_SOURCES)
    }

    @Test
    fun bookmarkTogglePersists() {
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test Book")
        composeRule.awaitTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
        composeRule.onNodeWithTag("${SearchTags.BOOKMARK_TOGGLE}.LIBRIVOX.book1").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRIVOX:book1" in FakeHolder.bookRepository.bookmarked
        }
        assertTrue("LIBRIVOX:book1" in FakeHolder.bookRepository.bookmarked)
    }

    @Test
    fun categoryDirectoryFiltersAndOpensCanonicalResults() {
        goToSearch()
        composeRule.onNodeWithTag("${SearchTags.BROWSE_CARD}.CATEGORIES").performClick()
        composeRule.awaitTag(SearchTags.CATEGORY_DIRECTORY)
        composeRule.onNodeWithTag("${SearchTags.CATEGORY_ITEM}.fantasy_scifi").assertExists()

        composeRule.onNodeWithTag(SearchTags.CATEGORY_FILTER_FIELD).performTextInput("History")
        composeRule.onNodeWithTag("${SearchTags.CATEGORY_ITEM}.history").assertExists()
        assertTrue(
            composeRule.onAllNodesWithTag("${SearchTags.CATEGORY_ITEM}.fantasy_scifi")
                .fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithTag(SearchTags.CATEGORY_FILTER_FIELD).performTextClearance()

        composeRule.onNodeWithTag(SearchTags.CATEGORY_LIST).performScrollToIndex(0)
        composeRule.onNodeWithTag("${SearchTags.CATEGORY_ITEM}.fantasy_scifi").performClick()
        composeRule.awaitTag("${SearchTags.CANONICAL_GENRE_CHIP}.fantasy_scifi")
        composeRule.onNodeWithTag("${SearchTags.CANONICAL_GENRE_CHIP}.fantasy_scifi").assertIsSelected()
        composeRule.onNodeWithTag(SearchTags.FIELD).assertExists()
        assertTrue(composeRule.onAllNodesWithTag(SearchTags.GENRE_CHIP_BAR).fetchSemanticsNodes().isEmpty())

        composeRule.onNodeWithTag("${SearchTags.CANONICAL_GENRE_CHIP}.fantasy_scifi").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${SearchTags.CANONICAL_GENRE_CHIP}.fantasy_scifi")
                .fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun categoryDirectoryBackReturnsToLanding() {
        goToSearch()
        composeRule.onNodeWithTag("${SearchTags.BROWSE_CARD}.CATEGORIES").performClick()
        composeRule.awaitTag(SearchTags.CATEGORY_DIRECTORY)
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(SearchTags.LANDING)
        assertTrue(composeRule.onAllNodesWithTag(SearchTags.CATEGORY_DIRECTORY).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun entityBrowseEntrySubmitsIntoFocusedResults() {
        goToSearch()
        composeRule.onNodeWithTag("${SearchTags.BROWSE_CARD}.AUTHORS").performClick()
        composeRule.awaitTag(SearchTags.ENTITY_BROWSE_PAGE)
        composeRule.onNodeWithTag(SearchTags.ENTITY_BROWSE_FIELD).performTextInput("Author A")
        composeRule.onNodeWithTag(SearchTags.ENTITY_BROWSE_SUBMIT).performClick()
        composeRule.awaitTag(SearchTags.FOCUS_TAB_BAR)
        composeRule.onNodeWithTag("${SearchTags.FOCUS_TAB}.AUTHORS").assertIsSelected()
        composeRule.onNodeWithTag(SearchTags.FIELD).assertExists()
    }

    @Test
    fun filterSheetAppliesFacetsAndClears() {
        // Design 5.3: facets combine (AND across, OR within); local facets
        // carry an honest coverage note; Clear is one action.
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            org.readaloud.app.domain.model.BookSource.LIBRIVOX to listOf(
                org.readaloud.app.domain.model.Book(
                    id = "s1", source = org.readaloud.app.domain.model.BookSource.LIBRIVOX,
                    title = "Short One", author = "A", durationMs = 3_600_000L,
                ),
                org.readaloud.app.domain.model.Book(
                    id = "m1", source = org.readaloud.app.domain.model.BookSource.LIBRIVOX,
                    title = "Medium One", author = "A", durationMs = 18_000_000L,
                ),
            ),
        )
        goToSearch()
        openSearchField()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("test")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.s1")
                .fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.m1")
                    .fetchSemanticsNodes().isNotEmpty()
        }
        // The facet row stays reachable with the query active; no close needed.
        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SHEET)
        composeRule.onNodeWithTag("${SearchTags.DURATION_CHIP}.SHORT").performScrollTo()
        composeRule.onNodeWithTag("${SearchTags.DURATION_CHIP}.SHORT").performClick()
        // The medium book drops out; the short one stays; coverage is stated.
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.m1")
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.s1").assertExists()
        composeRule.onNodeWithTag("${SearchTags.COVERAGE_NOTE}.local").assertExists()
        // Clear lives below the fold in the scrolling sheet.
        composeRule.onNodeWithTag(SearchTags.CLEAR_FACETS).performScrollTo()
        composeRule.onNodeWithTag(SearchTags.CLEAR_FACETS).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.m1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SearchTags.SHELF_DONE).performClick()
    }

    @Test
    fun recentQueriesRecordOnSubmitAndClear() {
        // Autocomplete v1 (design 5.2): recents are local, bounded and
        // clearable; they show while the field is open and blank.
        goToSearch()
        openSearchField()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test Book")
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.lastSearchQuery?.query == "Test Book"
        }
        // Submitting via the IME action records the query; closing the field
        // records it too, so the E2E drives the close button.
        composeRule.onNodeWithTag(SearchTags.CLOSE).performClick()
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.RECENT_BAR)
        composeRule.onNodeWithTag("${SearchTags.RECENT_ITEM}.Test Book").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.lastSearchQuery?.query == "Test Book"
        }
        // Clearing recents hides the bar.
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextClearance()
        composeRule.onNodeWithTag(SearchTags.RECENT_CLEAR).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag(SearchTags.RECENT_BAR).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun errorStateShowsRetry() {
        FakeHolder.bookRepository.throwOnSearch = java.io.IOException("test")
        goToSearch()
        openSearchField()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("anything")
        composeRule.awaitTag(SearchTags.RETRY)
        composeRule.onNodeWithTag(SearchTags.ERROR_TEXT).assertExists()
    }

    @Test
    fun retryRecoversAfterError() {
        FakeHolder.bookRepository.throwOnSearch = java.io.IOException("test")
        goToSearch()
        openSearchField()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("anything")
        composeRule.awaitTag(SearchTags.RETRY)
        FakeHolder.bookRepository.throwOnSearch = null
        composeRule.onNodeWithTag(SearchTags.RETRY).performClick()
        composeRule.awaitTagGone(SearchTags.RETRY, timeoutMs = 3000)
    }

    /**
     * F7.11: load-more with a heavy facet. Two REAL pages (page 0 = 20 books,
     * page 1 = 5), short and long titles interleaved. The duration facet is
     * applied locally on every page, so the append must arrive PRE-filtered:
     * page 1's short books join the list and its long books never surface -
     * the facet retires nothing that a later page needs.
     */
    @Test
    fun loadMoreAppendsUnderADurationFacet() {
        val page0 = (0 until 20).map { i ->
            if (i % 2 == 0) {
                org.readaloud.app.domain.model.Book(
                    id = "s$i", source = org.readaloud.app.domain.model.BookSource.LIBRIVOX,
                    title = "Load Short $i", author = "A", durationMs = 600_000L,
                )
            } else {
                org.readaloud.app.domain.model.Book(
                    id = "l$i", source = org.readaloud.app.domain.model.BookSource.LIBRIVOX,
                    title = "Load Long $i", author = "A", durationMs = 18_000_000L * 5,
                )
            }
        }
        val page1 = (20 until 25).map { i ->
            if (i % 2 == 0) {
                org.readaloud.app.domain.model.Book(
                    id = "s$i", source = org.readaloud.app.domain.model.BookSource.LIBRIVOX,
                    title = "Load Short $i", author = "A", durationMs = 600_000L,
                )
            } else {
                org.readaloud.app.domain.model.Book(
                    id = "l$i", source = org.readaloud.app.domain.model.BookSource.LIBRIVOX,
                    title = "Load Long $i", author = "A", durationMs = 18_000_000L * 5,
                )
            }
        }
        FakeHolder.bookRepository.perSourcePages = mapOf(
            org.readaloud.app.domain.model.BookSource.LIBRIVOX to listOf(page0, page1),
        )

        goToSearch()
        openSearchField()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Load")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag(
                "${SearchTags.RESULT_ROW}.LIBRIVOX.s0",
            ).fetchSemanticsNodes().isNotEmpty()
        }

        // The heavy facet: duration SHORT - a LOCAL facet that filters the
        // merged page after the federation.
        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SHEET)
        composeRule.onNodeWithTag("${SearchTags.DURATION_CHIP}.SHORT").performScrollTo()
        composeRule.onNodeWithTag("${SearchTags.DURATION_CHIP}.SHORT").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.l1")
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(SearchTags.SHELF_DONE).performClick()

        // The load-more trigger is the viewport observer (M36): scrolling
        // near the end of the BOOKS list continues the page automatically.
        // (The tagged manual button only appears once the empty-append bound
        // retires the automatic offer, so there is nothing to tap here.)
        composeRule.onNodeWithTag("${SearchTags.FOCUS_TAB}.BOOKS").performClick()
        // The results list is one LazyColumn (the screen's own tag): scroll
        // it to the last page-0 row - the viewport observer (M36) continues
        // the page when the end comes into view. (The tagged manual button
        // only appears once the empty-append bound retires the automatic
        // offer, so there is nothing to tap here.)
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.search.SEARCH_LIST_TAG)
            .performScrollToNode(
                androidx.compose.ui.test.hasTestTag("${SearchTags.RESULT_ROW}.LIBRIVOX.s18"),
            )
        composeRule.waitForIdle()

        // Page 1 arrived, and the facet still filters: page 1's shorts join,
        // its longs never surface.
        // Appended rows below the fold are not yet composed in LazyColumn on
        // shorter viewports (e.g. API 29 1080x2220): scroll until s22 composes.
        composeRule.waitUntil(timeoutMillis = 10000) {
            runCatching {
                composeRule.onNodeWithTag(org.readaloud.app.ui.screens.search.SEARCH_LIST_TAG)
                    .performScrollToNode(
                        androidx.compose.ui.test.hasTestTag("${SearchTags.RESULT_ROW}.LIBRIVOX.s22"),
                    )
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.s22").assertExists()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(SearchTags.LOAD_MORE).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.l21")
            .fetchSemanticsNodes().isEmpty().let { assertTrue("long rows stay filtered", it) }
    }
}