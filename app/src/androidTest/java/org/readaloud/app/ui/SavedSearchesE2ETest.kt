// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SavedSearchQuery
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.library.LibraryTags
import org.readaloud.app.ui.screens.savedsearches.SavedSearchesTags
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * E2E: Phase 12 saved searches. Save the active query from the search field,
 * manage it from Library > Saved (run / pin / rename / delete).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class SavedSearchesE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun openSearchFieldAndType(text: String) {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput(text)
    }

    @Test
    fun saveQueryFromSearchThenRunItFromLibrary() {
        openSearchFieldAndType("Test")
        composeRule.onNodeWithTag(SearchTags.SAVE).performClick()
        composeRule.awaitTag(SearchTags.SAVE_NAME_FIELD)
        composeRule.onNodeWithTag(SearchTags.SAVE_CONFIRM).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            FakeHolder.savedSearchRepository.searches.value.size == 1
        }
        val id = FakeHolder.savedSearchRepository.searches.value.single().id

        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.SAVED_SEARCHES).performClick()
        composeRule.awaitTag("${SavedSearchesTags.ROW}.$id")

        // Run: lands back on the Search tab with the saved query applied.
        composeRule.onNodeWithTag("${SavedSearchesTags.RUN}.$id").performClick()
        composeRule.awaitTag(SearchTags.FIELD)
    }

    @Test
    fun pinAndDeleteASavedSearch() {
        kotlinx.coroutines.runBlocking {
            FakeHolder.savedSearchRepository.save(
                "German tales",
                SavedSearchQuery(text = "german", source = BookSource.LIBRIVOX),
            )
        }
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.SAVED_SEARCHES).performClick()
        composeRule.awaitTag("${SavedSearchesTags.PIN}.saved-1")

        composeRule.onNodeWithTag("${SavedSearchesTags.PIN}.saved-1").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            FakeHolder.savedSearchRepository.searches.value.single().pinnedToHome
        }

        composeRule.onNodeWithTag("${SavedSearchesTags.DELETE}.saved-1").performClick()
        composeRule.awaitTag(SavedSearchesTags.EMPTY)
    }

    @Test
    fun renameUpdatesTheSavedSearchName() {
        kotlinx.coroutines.runBlocking {
            FakeHolder.savedSearchRepository.save(
                "Old name",
                SavedSearchQuery(text = "old", source = BookSource.LIBRIVOX),
            )
        }
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.SAVED_SEARCHES).performClick()
        composeRule.awaitTag("${SavedSearchesTags.RENAME}.saved-1")

        composeRule.onNodeWithTag("${SavedSearchesTags.RENAME}.saved-1").performClick()
        composeRule.awaitTag(SavedSearchesTags.RENAME_FIELD)
        composeRule.onNodeWithTag(SavedSearchesTags.RENAME_FIELD).performTextReplacement("New name")
        composeRule.onNodeWithTag(SavedSearchesTags.RENAME_CONFIRM).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            FakeHolder.savedSearchRepository.searches.value.single().name == "New name"
        }
    }
}