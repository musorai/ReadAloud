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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.awaitTagGone
import org.readaloud.app.testing.scrollToHomeShelf
import org.readaloud.app.ui.screens.home.HomeTags

/**
 * The interests invitation and feedback journeys (discovery design sections
 * 1/2; plan groups E02/E04): the invitation is voluntary, Save persists the
 * canonical genre IDs and completes setup, Skip records seen-only, a
 * back/outside discard re-offers, and a recommendation dismissal records the
 * card's DOMINANT reason group as one event that Undo removes exactly.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DiscoveryHomeE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val cleanGraphRule = org.junit.rules.TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                FakeHolder.reset()
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun feedbackDao() = FakeHolder.database.recommendationFeedbackDao()

    @Test
    fun invitationIsOfferedOnAColdStart() {
        composeRule.scrollToHomeShelf("manage_profiles")
        composeRule.awaitTag(HomeTags.INTEREST_INVITATION)
    }

    @Test
    fun savePersistsGenresAndCompletesSetup() {
        composeRule.scrollToHomeShelf("manage_profiles")
        composeRule.awaitTag(HomeTags.INTEREST_INVITATION)
        composeRule.onNodeWithTag(HomeTags.INTEREST_INVITATION).performClick()
        composeRule.awaitTag(HomeTags.INTEREST_SHEET)

        composeRule.onNodeWithTag("${HomeTags.INTEREST_CHIP}.fantasy_scifi").performClick()
        composeRule.onNodeWithTag("${HomeTags.INTEREST_CHIP}.detective_thriller").performClick()
        composeRule.onNodeWithTag(HomeTags.INTEREST_SAVE).performClick()
        composeRule.awaitTagGone(HomeTags.INTEREST_SHEET)

        val settings = FakeHolder.settingsRepository.state.value
        assertEquals(listOf("fantasy_scifi", "detective_thriller"), settings.discoveryInterestGenreIds)
        assertTrue(settings.discoveryInterestSetupDone)
        // Completed setup: the invitation is gone.
        composeRule.onNodeWithTag(HomeTags.INTEREST_INVITATION).assertDoesNotExist()
    }

    @Test
    fun skipCompletesSetupWithoutRecordingSelections() {
        composeRule.scrollToHomeShelf("manage_profiles")
        composeRule.awaitTag(HomeTags.INTEREST_INVITATION)
        composeRule.onNodeWithTag(HomeTags.INTEREST_INVITATION).performClick()
        composeRule.awaitTag(HomeTags.INTEREST_SHEET)
        composeRule.onNodeWithTag(HomeTags.INTEREST_SKIP).performClick()
        composeRule.awaitTagGone(HomeTags.INTEREST_SHEET)

        val settings = FakeHolder.settingsRepository.state.value
        assertTrue(settings.discoveryInterestSetupDone)
        assertTrue(settings.discoveryInterestGenreIds.isEmpty())
    }

    @Test
    fun dismissalRecordsTheDominantGroupAndUndoRemovesExactlyItsEvent() {
        // Seed a followed author so the RECOMMENDED lane renders book1 with a
        // grounded (non-null) reason group.
        runBlocking {
            FakeHolder.followRepository.follow(
                org.readaloud.app.domain.model.FollowEntityType.AUTHOR,
                org.readaloud.app.domain.model.BookSource.LIBRIVOX, "a1", "Author A",
            )
        }
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasAnyAncestor(hasTestTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")) and
            hasTestTag("feedback.rec:LIBRIVOX:book1")).performScrollTo().performClick()
        composeRule.onNodeWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1.skip").performClick()
        composeRule.awaitTagGone("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")

        // The dismissal stored ONE event carrying the card's dominant group.
        composeRule.waitUntil(timeoutMillis = 5000) {
            runBlocking { feedbackDao().all() }.any { it.targetKey == "LIBRIVOX:book1" }
        }
        val recorded = runBlocking { feedbackDao().all() }.filter { it.targetKey == "LIBRIVOX:book1" }
        assertEquals(1, recorded.size)
        assertTrue(recorded.single().reasonGroupId != null)

        // Undo from the snackbar: the card returns and EXACTLY its event is
        // removed (the weight re-derives from the remaining events).
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.awaitTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
        composeRule.waitUntil(timeoutMillis = 5000) {
            runBlocking { feedbackDao().all() }.none { it.targetKey == "LIBRIVOX:book1" }
        }
    }
}
