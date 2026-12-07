package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.search.SearchTags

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
    val notificationPermission = androidx.test.rule.GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS,
    )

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