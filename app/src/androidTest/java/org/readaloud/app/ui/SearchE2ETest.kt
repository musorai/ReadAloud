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
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class SearchE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    @Test
    fun showsNewReleasesOnLaunch() {
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithText("Test Book One").assertExists()
        composeRule.onNodeWithText("Тестовая книга Два").assertExists()
    }

    @Test
    fun typingFiltersResults() {
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test Book")
        composeRule.onNodeWithText("Test Book One").assertExists()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.lastSearchQuery?.query == "Test Book"
        }
    }

    @Test
    fun sourceChipsSwitchSource() {
        // Type a query first so switching sources triggers a search (not a browse reload)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test")
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.lastSearchQuery?.source ==
                org.readaloud.app.domain.model.BookSource.LIBRIVOX
        }
        composeRule.onNodeWithTag(SearchTags.SOURCE_CHIP_AKNINGA).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.lastSearchQuery?.source ==
                org.readaloud.app.domain.model.BookSource.AKNINGA
        }
    }

    @Test
    fun bookmarkTogglePersists() {
        composeRule.onNodeWithTag("${SearchTags.BOOKMARK_TOGGLE}.LIBRIVOX.book1").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRIVOX:book1" in FakeHolder.bookRepository.bookmarked
        }
        assertTrue("LIBRIVOX:book1" in FakeHolder.bookRepository.bookmarked)
    }

    @Test
    fun genreBarScrollsToRevealAllGenres() {
        // First chips visible immediately
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Drama").assertExists()
        // Last verified genre requires scrolling the LazyRow
        composeRule.onNodeWithTag(SearchTags.GENRE_CHIP_BAR)
            .performScrollToIndex(org.readaloud.app.ui.screens.search.VERIFIED_GENRES.lastIndex)
        composeRule.onNodeWithTag(
            "${SearchTags.GENRE_CHIP}.${org.readaloud.app.ui.screens.search.VERIFIED_GENRES.last()}"
        ).assertExists()
    }

    @Test
    fun genreMultiSelectQueriesEachGenreAndToggles() {
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Drama").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.searchQueries.any { it.genre == "Drama" }
        }
        // Comedy (index 5) is outside the LazyRow's composed window; scroll to it
        composeRule.onNodeWithTag(SearchTags.GENRE_CHIP_BAR).performScrollToIndex(5)
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Comedy").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.searchQueries.any { it.genre == "Comedy" }
        }
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Comedy").assertIsSelected()
        // Scroll back to toggle Drama off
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
        // Switch to akniga: section chips with the site's original Russian labels
        composeRule.onNodeWithTag(SearchTags.SOURCE_CHIP_AKNINGA).performClick()
        composeRule.awaitTag("${SearchTags.GENRE_CHIP}.fantasy")
        composeRule.onNodeWithText("Фантастика, фэнтези").assertExists()
        // LibriVox genre chips are gone
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Drama").assertDoesNotExist()
        // Tapping a section queries the repository with the slug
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
        // trigger a search to hit the error path; debounce is 300ms so wait for the node
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("anything")
        composeRule.awaitTag(SearchTags.RETRY)
        composeRule.onNodeWithTag(SearchTags.ERROR_TEXT).assertExists()
    }

    @Test
    fun retryRecoversAfterError() {
        FakeHolder.bookRepository.throwOnSearch = java.io.IOException("test")
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("anything")
        composeRule.awaitTag(SearchTags.RETRY)
        // clear the failure and retry
        FakeHolder.bookRepository.throwOnSearch = null
        composeRule.onNodeWithTag(SearchTags.RETRY).performClick()
        composeRule.awaitTagGone(SearchTags.RETRY, timeoutMs = 3000)
    }
}