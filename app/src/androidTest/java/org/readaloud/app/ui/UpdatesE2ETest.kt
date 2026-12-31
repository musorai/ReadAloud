// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.library.LibraryTags
import org.readaloud.app.ui.screens.updates.UpdatesTags

/**
 * E2E: the Your Updates feed (plan Task 15.3, feed half). Rows carry their
 * grounded reason; dismissing hides an event; mark-all clears the unseen
 * state; tapping opens the book. The feed works with notifications off.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class UpdatesE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun seedEvent(
        id: String = "LIBRIVOX:b1:AUTHOR",
        bookId: String = "b1",
        title: String = "New Book",
        seen: Boolean = false,
    ) {
        runBlocking {
            FakeHolder.updateRepository.recordIfAbsent(
                UpdateEvent(
                    id = id,
                    bookSource = BookSource.LIBRIVOX,
                    bookId = bookId,
                    title = title,
                    author = "Author A",
                    reasonType = FollowEntityType.AUTHOR,
                    reasonLabel = "Author A",
                    createdAt = System.currentTimeMillis(),
                    seen = seen,
                    dismissed = false,
                ),
            )
        }
    }

    private fun openUpdates() {
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.UPDATES).performClick()
    }

    @Test
    fun emptyFeedShowsTheEmptyState() {
        openUpdates()
        composeRule.awaitTag(UpdatesTags.EMPTY)
    }

    @Test
    fun rowsCarryGroundedReasonsAndDismissHidesThem() {
        seedEvent()
        openUpdates()
        composeRule.awaitTag("${UpdatesTags.ROW}.LIBRIVOX:b1:AUTHOR")
        // The reason is the real follow that produced the event.
        composeRule.onNodeWithText("Author A · Authors").assertExists()

        composeRule.onNodeWithTag("${UpdatesTags.DISMISS}.LIBRIVOX:b1:AUTHOR").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(UpdatesTags.EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun markAllSeenClearsTheActionAndTapOpensTheBook() {
        seedEvent(id = "LIBRIVOX:book1:AUTHOR", bookId = "book1", title = "Test Book One")
        openUpdates()
        composeRule.awaitTag(UpdatesTags.MARK_ALL)
        composeRule.awaitTag("${UpdatesTags.ROW}.LIBRIVOX:book1:AUTHOR")
        composeRule.onNodeWithTag(UpdatesTags.MARK_ALL).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(UpdatesTags.MARK_ALL).fetchSemanticsNodes().isEmpty()
        }
        // Tapping the row opens the book (and marks it seen on the way).
        composeRule.onNodeWithTag("${UpdatesTags.ROW}.LIBRIVOX:book1:AUTHOR").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
    }
}