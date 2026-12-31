// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.scrollToHomeShelf
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.following.FollowingTags
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.library.LibraryTags

/**
 * E2E: Phase 12 following. Follow the author from the book detail, manage the
 * follow from Library > Following, and unfollow again.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class FollowingE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun openBook1Detail() {
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
        composeRule.onNodeWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
    }

    @Test
    fun followAuthorFromDetailShowsInFollowingList() {
        openBook1Detail()
        composeRule.onNodeWithTag(BookDetailTags.FOLLOW_AUTHOR).performClick()
        // The fake repository sees the follow immediately (provider-scoped id).
        composeRule.waitUntil(timeoutMillis = 5_000) {
            FakeHolder.followRepository.follows.value.size == 1
        }
        val followId = FakeHolder.followRepository.follows.value.single().id

        // Back to Library, open Following, and the author row is there.
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.FOLLOWING).performClick()
        composeRule.awaitTag("${FollowingTags.SECTION}.AUTHOR")
        composeRule.onNodeWithTag("${FollowingTags.ROW}.$followId").assertExists()

        // Unfolding empties the list; nothing else is touched.
        composeRule.onNodeWithTag("${FollowingTags.UNFOLLOW}.$followId").performClick()
        composeRule.awaitTag(FollowingTags.EMPTY)
    }

    @Test
    fun followingEmptyStateShowsWhenNothingFollowed() {
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.FOLLOWING).performClick()
        composeRule.awaitTag(FollowingTags.EMPTY)
    }

    @Test
    fun togglingAuthorOffInDetailRemovesTheFollow() {
        openBook1Detail()
        composeRule.onNodeWithTag(BookDetailTags.FOLLOW_AUTHOR).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            FakeHolder.followRepository.follows.value.size == 1
        }
        composeRule.onNodeWithTag(BookDetailTags.FOLLOW_AUTHOR).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            FakeHolder.followRepository.follows.value.isEmpty()
        }
    }
}