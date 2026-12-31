// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.scrollToHomeShelf
import org.readaloud.app.ui.screens.home.HomeTags

/**
 * E2E: the Recommended lane (plan Task 15.2). The fake catalogue serves
 * book1 by "Author A"; following that author makes the engine recommend the
 * book with a grounded reason, and "Not interested" dismisses it with an
 * undoable snackbar. Cold start (no signals) never invents recommendations:
 * the lane stays hidden.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class RecommendationShelfE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // Home starts reading the feed and charts when the activity is created.
    @get:Rule(order = 1)
    val reset = org.readaloud.app.testing.FakeHolderResetRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun followAuthorA() {
        runBlocking {
            FakeHolder.followRepository.follow(
                FollowEntityType.AUTHOR, BookSource.LIBRIVOX, "a1", "Author A",
            )
        }
    }

    @Test
    fun coldStartUsesBalancedInsteadOfADuplicateRecommendationShelf() {
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.DISCOVERY_PROFILE.default-balanced")
        composeRule.onNodeWithTag("${HomeTags.SHELF_SECTION}.RECOMMENDED").assertDoesNotExist()
        composeRule.onNodeWithTag("${HomeTags.SEE_ALL}.DISCOVERY_PROFILE.default-balanced").performClick()
        composeRule.awaitTag("picks.filter")
    }

    @Test
    fun followedAuthorDrivesTheLaneWithAGroundedReason() {
        followAuthorA()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // The reason is the real signal: a followed author.
        composeRule.onNodeWithText("Author you follow").assertExists()
    }

    @Test
    fun removedFinishedBookStaysSuppressed() {
        // Continue-listing removal design 4.2 (UNCHANGED by contract): the
        // recommendation completed-suppression sees removed books - a removed
        // FINISHED book must stay suppressed. book1 arrives as a candidate
        // through the new-releases feed (the lane collector's filter drops the
        // removed continue item, the feed does not); the followed-author
        // signal alone must not resurrect it. The companion test
        // followedAuthorDrivesTheLaneWithAGroundedReason proves the signal
        // DOES recommend book1 when it is not finished, so this assertion is
        // not vacuous.
        val now = System.currentTimeMillis()
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = Book(id = "book1", source = BookSource.LIBRIVOX, title = "Test Book One", author = "Author A"),
                position = PlaybackPosition(
                    "book1", BookSource.LIBRIVOX, "book1-ch1", 60_000, now, removedAt = now,
                ),
                chapterIndex = 2, chapterCount = 3, progressFraction = 1f, isFinished = true,
            ),
        )
        FakeHolder.playbackRepository.seedPosition(
            PlaybackPosition("book1", BookSource.LIBRIVOX, "book1-ch1", 60_000, now, removedAt = now),
        )
        followAuthorA()
        // Let the discovery lane settle first (the feed is what seeds the
        // candidate), then assert book1 is never recommended.
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.DISCOVERY_PROFILE.default-balanced")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.AKNINGA.book2")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.onAllNodesWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
            .fetchSemanticsNodes().isEmpty().let { assertTrue(it) }
    }

    @Test
    fun notInterestedDismissesAndUndoRestores() {
        followAuthorA()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // The interests invitation sits above the lanes (discovery design 1);
        // scroll the card's skip affordance fully into view before tapping.
        composeRule.onNode(hasAnyAncestor(hasTestTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")) and
            hasTestTag("feedback.rec:LIBRIVOX:book1")).performScrollTo().performClick()
        composeRule.onNodeWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1.skip").performClick()
        // Dismissed: the lane row is gone (and persisted in settings).
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
                .fetchSemanticsNodes().isEmpty()
        }
        // Undo at the moment of dismissal restores it.
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }
}