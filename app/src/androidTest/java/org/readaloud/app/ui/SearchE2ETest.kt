package org.readaloud.app.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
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
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.testing.FakeHolder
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
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = androidx.test.rule.GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS
    )

    @Before
    fun setup() {
        FakeHolder.reset()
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
    fun showsNewReleasesAfterTabSwitch() {
        goToSearch()
        composeRule.onNodeWithText("Test Book One").assertExists()
        composeRule.onNodeWithText("Тестовая книга Два").assertExists()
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
        // The federated browse loads asynchronously; wait for a row first.
        composeRule.awaitTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
        composeRule.onNodeWithTag("${SearchTags.BOOKMARK_TOGGLE}.LIBRIVOX.book1").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRIVOX:book1" in FakeHolder.bookRepository.bookmarked
        }
        assertTrue("LIBRIVOX:book1" in FakeHolder.bookRepository.bookmarked)
    }

    @Test
    fun genreBarScrollsToRevealAllGenres() {
        goToSearch()
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Drama").assertExists()
        composeRule.onNodeWithTag(SearchTags.GENRE_CHIP_BAR)
            .performScrollToIndex(org.readaloud.app.ui.screens.search.VERIFIED_GENRES.lastIndex)
        composeRule.onNodeWithTag(
            "${SearchTags.GENRE_CHIP}.${org.readaloud.app.ui.screens.search.VERIFIED_GENRES.last()}"
        ).assertExists()
    }

    @Test
    fun genreMultiSelectQueriesEachGenreAndToggles() {
        goToSearch()
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Drama").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.searchQueries.any { it.genre == "Drama" }
        }
        composeRule.onNodeWithTag(SearchTags.GENRE_CHIP_BAR).performScrollToIndex(5)
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Comedy").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.searchQueries.any { it.genre == "Comedy" }
        }
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Comedy").assertIsSelected()
        composeRule.onNodeWithTag(SearchTags.GENRE_CHIP_BAR).performScrollToIndex(0)
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Drama").assertIsSelected()
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Drama").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.searchQueries.count { it.genre == "Comedy" } >= 2
        }
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Drama").assertIsNotSelected()
    }

    @Test
    fun genreBarShowsFederatedUnionWithOriginalLabels() {
        // The chip bar is the union across enabled sources (design 5.1):
        // LibriVox genres and akniga sections coexist; a section routes only
        // to the source whose vocabulary carries it.
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.GENRE_CHIP_BAR).performScrollToIndex(12)
        composeRule.onNodeWithText("Фантастика, фэнтези").assertExists()
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.fantasy").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.searchQueries.any {
                it.genre == "fantasy" && it.source == org.readaloud.app.domain.model.BookSource.AKNINGA
            }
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
}