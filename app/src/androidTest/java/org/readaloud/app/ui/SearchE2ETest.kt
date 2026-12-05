package org.readaloud.app.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
    fun sourceMenuSwitchesSource() {
        goToSearch()
        openSearchField()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test")
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.lastSearchQuery?.source ==
                org.readaloud.app.domain.model.BookSource.LIBRIVOX
        }
        // The source dropdown lives in the closed-state title slot; closing the
        // field returns to browse mode, then the menu switches source.
        composeRule.onNodeWithTag(SearchTags.CLOSE).performClick()
        composeRule.onNodeWithTag(SearchTags.SOURCE_MENU).performClick()
        composeRule.onNodeWithTag("${SearchTags.SOURCE_MENU_ITEM}.AKNINGA").performClick()
        composeRule.awaitTag("${SearchTags.GENRE_CHIP}.fantasy")
    }

    @Test
    fun bookmarkTogglePersists() {
        goToSearch()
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
    fun genreBarShowsAknigaSectionsWithOriginalLabels() {
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.SOURCE_MENU).performClick()
        composeRule.onNodeWithTag("${SearchTags.SOURCE_MENU_ITEM}.AKNINGA").performClick()
        composeRule.awaitTag("${SearchTags.GENRE_CHIP}.fantasy")
        composeRule.onNodeWithText("Фантастика, фэнтези").assertExists()
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Drama").assertDoesNotExist()
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.fantasy").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.searchQueries.any {
                it.genre == "fantasy" && it.source == org.readaloud.app.domain.model.BookSource.AKNINGA
            }
        }
    }

    @Test
    fun sortMenuSelectsAndPersists() {
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.SORT).performClick()
        composeRule.onNodeWithTag("${SearchTags.SORT_ITEM}.TITLE").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.browseSort ==
                org.readaloud.app.domain.model.BrowseSort.TITLE
        }
        // Reopening the menu shows the check mark on the selected key
        composeRule.onNodeWithTag(SearchTags.SORT).performClick()
        composeRule.onNodeWithTag("${SearchTags.SORT_ITEM}.TITLE").assertExists()
    }

    @Test
    fun sortIconHiddenWhileQueryActive() {
        goToSearch()
        openSearchField()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test")
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.lastSearchQuery?.query == "Test"
        }
        composeRule.onNodeWithTag(SearchTags.SORT).assertDoesNotExist()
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