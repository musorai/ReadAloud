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
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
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

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun followAuthorA() {
        runBlocking {
            FakeHolder.followRepository.follow(
                FollowEntityType.AUTHOR, BookSource.LIBRIVOX, "a1", "Author A",
            )
        }
    }

    @Test
    fun coldStartWithoutSignalsShowsNoRecommendations() {
        // The discovery lane settles first; without any signal the
        // Recommended lane never appears.
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.RECENTLY_AVAILABLE")
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("${HomeTags.SHELF_SECTION}.RECOMMENDED").assertDoesNotExist()
    }

    @Test
    fun followedAuthorDrivesTheLaneWithAGroundedReason() {
        followAuthorA()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.RECOMMENDED.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // The reason is the real signal: a followed author.
        composeRule.onNodeWithText("Author you follow").assertExists()
    }

    @Test
    fun notInterestedDismissesAndUndoRestores() {
        followAuthorA()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.RECOMMENDED.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${HomeTags.CARD}.RECOMMENDED.LIBRIVOX.book1.skip").performClick()
        // Dismissed: the lane row is gone (and persisted in settings).
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.RECOMMENDED.LIBRIVOX.book1")
                .fetchSemanticsNodes().isEmpty()
        }
        // Undo at the moment of dismissal restores it.
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.RECOMMENDED.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }
}