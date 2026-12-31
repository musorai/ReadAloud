// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SavedSearchQuery
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.home.HomeTags

/**
 * E2E: pinned saved searches render as Home shelves (Phase 12 completion).
 * The lane reruns the saved query against the current catalogues; unpinning
 * removes the shelf. The lane is a preview - the full saved-search flow
 * (genres, sort) reruns through the Saved searches screen.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class SavedSearchShelfE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun seedPinnedSearch(name: String): String {
        val saved = runBlocking {
            FakeHolder.savedSearchRepository.save(
                name,
                SavedSearchQuery(text = "german tales", source = BookSource.LIBRIVOX),
            )
        }
        runBlocking { FakeHolder.savedSearchRepository.setPinned(saved.id, pinned = true) }
        composeRule.waitUntil(8000) {
            runCatching {
                composeRule.onNodeWithTag("home.shelves").performScrollToKey("SAVED_SEARCH:${saved.id}")
            }.isSuccess
        }
        return saved.id
    }

    @Test
    fun pinnedSavedSearchRendersAsHomeShelf() {
        val id = seedPinnedSearch("German tales")

        // The lane appears with the saved search's own name as its title.
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.SAVED_SEARCH.$id")
        composeRule.onNodeWithText("German tales").assertExists()
        // The rerun preview serves the fake catalogue's books.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.SAVED_SEARCH.$id.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${HomeTags.CARD}.SAVED_SEARCH.$id.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
    }

    @Test
    fun unpinningRemovesTheShelf() {
        val id = seedPinnedSearch("German tales")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.SAVED_SEARCH.$id.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking { FakeHolder.savedSearchRepository.setPinned(id, pinned = false) }
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onNodeWithTag("home.shelves").fetchSemanticsNode()
                .config[SemanticsProperties.IndexForKey]("SAVED_SEARCH:$id") < 0
        }
    }
}