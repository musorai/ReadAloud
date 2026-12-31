// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.search.SEARCH_LIST_TAG
import org.readaloud.app.ui.screens.search.SearchTags

/** Upper bound of drags the load-more test issues before it fails on its own wait. */
private const val MAX_DRAGS = 8

/**
 * E2E: the unified catalogue federation (unified catalogue design 7): one
 * query composes the enabled sources, results merge into a single list with
 * per-source provenance, and a failing source is reported instead of blanking
 * the others. The real UnifiedDiscoveryRepository runs in the test graph over
 * the fake book repository's per-source maps.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class UnifiedSearchE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun goToDiscover() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
    }

    private fun search(text: String) {
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput(text)
    }

    private fun federatedBooks() {
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to listOf(
                Book(id = "lv1", source = BookSource.LIBRIVOX, title = "LibriVox One", author = "A"),
            ),
            BookSource.INTERNET_ARCHIVE to listOf(
                Book(id = "ia1", source = BookSource.INTERNET_ARCHIVE, title = "Archive One", author = "B"),
            ),
        )
    }

    @Test
    fun oneQueryMergesResultsFromTwoProviders() {
        // Design 3: no mandatory source choice; both providers answer one query
        // and the merged list keeps per-source provenance in the row tags.
        federatedBooks()
        goToDiscover()
        search("test")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.lv1")
                .fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia1")
                    .fetchSemanticsNodes().isNotEmpty()
        }
        // Both providers were actually queried.
        val sources = FakeHolder.bookRepository.searchQueries.map { it.source }.toSet()
        org.junit.Assert.assertTrue("both providers queried", sources.containsAll(
            listOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE),
        ))
    }

    @Test
    fun failingSourceIsReportedAndOthersSurvive() {
        // Design 7.3: a failing source never blanks successful ones; the
        // coverage banner says how many sources were searched.
        federatedBooks()
        FakeHolder.bookRepository.throwOnSources = setOf(BookSource.INTERNET_ARCHIVE)
        goToDiscover()
        search("test")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.lv1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.awaitTag(SearchTags.PARTIAL_BANNER)
    }

    @Test
    fun laterPageFailureNeverMarksASucceededSourceUnavailable() {
        // The field-reported contradiction: page 0 succeeds everywhere (the
        // Internet Archive books are on screen), a LATER page fails on IA.
        // The coverage banner must not claim "Internet Archive unavailable"
        // beside Internet Archive results: outcomes merge across pages, and
        // a source that contributed books is never reported unavailable.
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to (1..20).map {
                Book(id = "lv$it", source = BookSource.LIBRIVOX, title = "LibriVox $it", author = "A")
            },
            BookSource.INTERNET_ARCHIVE to (1..20).map {
                Book(id = "ia$it", source = BookSource.INTERNET_ARCHIVE, title = "Archive $it", author = "B")
            },
        )
        // IA fails from page 1 on; the other sources exhaust after page 0.
        FakeHolder.bookRepository.throwOnSourcesFromPage = mapOf(BookSource.INTERNET_ARCHIVE to 1)
        FakeHolder.bookRepository.searchEmptyFromPage = 1

        goToDiscover()
        search("test")
        // Page 0: both providers' books are on screen, no banner.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia1")
                .fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.lv1")
                    .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodesWithTag(SearchTags.PARTIAL_BANNER)
            .fetchSemanticsNodes().isEmpty()
            .let { org.junit.Assert.assertTrue("page 0 complete: no banner", it) }

        // Page-0 Internet Archive books are on screen BEFORE the append:
        // survival across the merge is asserted here, where the rows are
        // composed (scrolling back after a long list is flaky in tests).
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia1").assertExists()

        // F7.8: the ALL preview never continues pages on its own - open the
        // full BOOKS list first, then scroll until the append fires. After
        // every drag the test waits on the concrete outcome - the page-1
        // query reaching the fake - and drags again only if that did not
        // happen.
        composeRule.onNodeWithTag(SEARCH_LIST_TAG).performScrollToNode(
            hasTestTag(SearchTags.SEE_ALL_BOOKS),
        )
        composeRule.onNodeWithTag(SearchTags.SEE_ALL_BOOKS).performClick()
        fun pageOneRequested() = FakeHolder.bookRepository.searchQueries.any {
            it.source == BookSource.INTERNET_ARCHIVE && it.page >= 1
        }
        var drags = 0
        while (!pageOneRequested() && drags < MAX_DRAGS) {
            // Finger moves up: the list content scrolls down (append fires).
            composeRule.dragList(from = 500f, to = -500f)
            drags++
            eventually(timeoutMillis = 1500) { pageOneRequested() }
        }
        composeRule.waitUntil(timeoutMillis = 8000) { pageOneRequested() }
        // The append is APPLIED once the view model withdraws the load-more
        // offer: page 1 is empty on LibriVox and fails on Internet Archive,
        // so no source reports a full page. The banner is decided in the same
        // state update; waitForIdle then flushes the recomposition.
        composeRule.waitUntil(timeoutMillis = 8000) {
            !composeRule.activity.searchViewModel.uiState.value.canLoadMore
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(SearchTags.PARTIAL_BANNER)
            .fetchSemanticsNodes().isEmpty()
            .let {
                org.junit.Assert.assertTrue(
                    "a succeeded source is never reported unavailable", it,
                )
            }
    }

    /** True when [condition] holds within [timeoutMillis]; false on a quiet timeout. */
    private fun eventually(timeoutMillis: Long, condition: () -> Boolean): Boolean = try {
        composeRule.waitUntil(timeoutMillis, condition)
        true
    } catch (e: ComposeTimeoutException) {
        false
    }

    /**
     * One tracked drag across the list, from center.y+from to center.y+to in
     * steps (a single jump loses tracking; intermediate points keep it).
     */
    private fun ComposeContentTestRule.dragList(from: Float, to: Float) {
        onRoot().performTouchInput {
            val x = center.x
            val y0 = center.y + from
            val y1 = center.y + to
            down(androidx.compose.ui.geometry.Offset(x, y0))
            moveTo(androidx.compose.ui.geometry.Offset(x, y0 + (y1 - y0) * 0.33f))
            moveTo(androidx.compose.ui.geometry.Offset(x, y0 + (y1 - y0) * 0.66f))
            moveTo(androidx.compose.ui.geometry.Offset(x, y1))
            up()
        }
    }

    @Test
    fun allSourcesFailedIsAnErrorNotZeroMatches() {
        // Design 7.3: an all-failed query is an error, distinct from empty.
        FakeHolder.bookRepository.throwOnSources = setOf(
            BookSource.LIBRIVOX,
            BookSource.INTERNET_ARCHIVE,
            BookSource.AKNINGA,
        )
        goToDiscover()
        search("test")
        composeRule.awaitTag(SearchTags.ERROR_TEXT)
        composeRule.onNodeWithTag(SearchTags.RETRY).assertExists()
    }

    @Test
    fun typeTabsNarrowResultsWithoutReQuerying() {
        // Design 5.2: type tabs narrow the displayed groups, not the providers.
        federatedBooks()
        goToDiscover()
        search("test")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.lv1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val callsBefore = FakeHolder.bookRepository.searchQueries.size
        composeRule.onNodeWithTag("${SearchTags.FOCUS_TAB}.BOOKS").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        org.junit.Assert.assertEquals(
            "focus tabs must not re-query",
            callsBefore,
            FakeHolder.bookRepository.searchQueries.size,
        )
    }
}