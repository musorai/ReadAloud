// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.fakeBooks
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.hasHomeShelf
import org.readaloud.app.testing.scrollToHomeShelf
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.miniplayer.MiniPlayerTags

/**
 * E2E: Home tab (Phase 11 shelf redesign). The hero card is gone; Home is a stack
 * of lanes (Continue Listening, Balanced) rendered with the shared book
 * card, and the mini-player is the persistent control surface for the current book.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class HomeE2ETest {

    companion object {
        /**
         * F8.5 review round: `continueListeningLaneResumeOpensPlayer` starts
         * the REAL PlaybackService; without this teardown the service keeps
         * saving positions into the shared fakes during the NEXT class's
         * tests (its lane waits were polluted in the batch run).
         */
        @org.junit.AfterClass
        @JvmStatic
        fun stopPlaybackService() {
            org.readaloud.app.testing.PlaybackServiceTearDown.stopAndSettle(
                androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            )
        }
    }

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // F8.5 review round: the reset runs BEFORE the activity launches (order
    // 1 vs 2), so the fresh HomeViewModel fetches THIS test's state instead
    // of the previous test's (a same-identity seed would otherwise be
    // deduped by the follows StateFlow and planned from a stale cache).
    @get:Rule(order = 1)
    val reset = org.readaloud.app.testing.FakeHolderResetRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    private val book1: Book = fakeBooks[0]

    @Before
    fun setup() {
    }

    private fun seedPosition(book: Book) {
        val position = PlaybackPosition(
            bookId = book.id,
            bookSource = book.source,
            chapterId = "${book.id}-ch1",
            positionMs = 30_000,
            updatedAt = System.currentTimeMillis(),
        )
        FakeHolder.playbackRepository.seedPosition(position)
    }

    @Test
    fun coldStartShowsBalancedLane() {
        // No history: the discovery lane (Balanced) appears, not a
        // "nothing playing" hero. The federated feed serves book1 on page 0.
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.DISCOVERY_PROFILE.default-balanced")
        // The lane renders while loading; wait for the federated feed to land.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag(
                "${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1",
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1").assertExists()
    }

    @Test
    fun balancedTapOpensDetail() {
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
        composeRule.onNodeWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE)
    }

    @Test
    fun continueLaneHiddenWithoutProgress() {
        // Wait for the discovery lane so the feed has settled, then assert the
        // Continue Listening lane is absent with no saved progress.
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.DISCOVERY_PROFILE.default-balanced")
        check(!composeRule.hasHomeShelf("CONTINUE_LISTENING"))
        composeRule.onNodeWithTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING").assertDoesNotExist()
    }

    @Test
    fun continueListeningLaneResumeOpensPlayer() {
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book1,
                position = PlaybackPosition(
                    book1.id, book1.source, "${book1.id}-ch2", 45_000, System.currentTimeMillis(),
                ),
                chapterIndex = 1,
                chapterCount = 3,
                progressFraction = 0.5f,
                isFinished = false,
            ),
        )
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_LISTENING.LIBRIVOX.book1.resume").performClick()
        // Resume starts playback from the saved position and opens the player.
        composeRule.awaitTag(org.readaloud.app.ui.screens.player.PlayerTags.PLAY_PAUSE, timeoutMs = 10_000)
    }

    @Test
    fun removedBooksLeaveTheContinueLane() {
        // Continue-listing removal design 4.2: the lane is one of the two
        // filtering list surfaces - the observations stay unfiltered, the
        // surface filters. The active book stays; the removed book leaves.
        val book2: Book = fakeBooks[1]
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book1,
                position = PlaybackPosition(
                    book1.id, book1.source, "${book1.id}-ch2", 45_000,
                    System.currentTimeMillis(),
                ),
                chapterIndex = 1,
                chapterCount = 3,
                progressFraction = 0.5f,
                isFinished = false,
            ),
            ContinueItem(
                book = book2,
                position = PlaybackPosition(
                    book2.id, book2.source, "${book2.id}-ch1", 10_000,
                    System.currentTimeMillis(),
                    removedAt = System.currentTimeMillis(),
                ),
                chapterIndex = 0,
                chapterCount = 3,
                progressFraction = 0.2f,
                isFinished = false,
            ),
        )
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_LISTENING.LIBRIVOX.book1").assertExists()
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_LISTENING.AKNINGA.book2").assertDoesNotExist()
    }

    @Test
    fun dismissButtonRemovesCardAndUndoRestores() {
        // Continue-listing removal design 2.1: the X removes the card
        // immediately; the snackbar Undo restores it with position and
        // progress intact.
        val position = PlaybackPosition(
            book1.id, book1.source, "${book1.id}-ch2", 45_000, System.currentTimeMillis(),
        )
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book1,
                position = position,
                chapterIndex = 1,
                chapterCount = 3,
                progressFraction = 0.5f,
                isFinished = false,
            ),
        )
        FakeHolder.playbackRepository.seedPosition(position)
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")
        val cardTag = "${HomeTags.CARD}.CONTINUE_LISTENING.LIBRIVOX.book1"
        composeRule.onNodeWithTag(cardTag).assertExists()

        // X: the card leaves the lane at once.
        composeRule.onNodeWithTag("$cardTag.dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isEmpty()
        }

        // Undo on the snackbar: the card returns, position and progress intact.
        composeRule.onNodeWithTag(HomeTags.SNACKBAR).assertExists()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isNotEmpty()
        }
        val stored = kotlinx.coroutines.runBlocking {
            FakeHolder.playbackRepository.getPosition(book1.id, book1.source)
        }
        check(stored != null) { "the position row survived the round trip" }
        check(stored!!.removedAt == null) { "the restore cleared the removal mark" }
        check(stored.positionMs == 45_000L) { "the saved position is intact" }
    }

    @Test
    fun longPressMenuRemovesCard() {
        // The accessible removal path (design 2.1): long-press opens the menu
        // with "Remove from Continue Listening"; choosing it removes the card.
        val position = PlaybackPosition(
            book1.id, book1.source, "${book1.id}-ch2", 45_000, System.currentTimeMillis(),
        )
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book1,
                position = position,
                chapterIndex = 1,
                chapterCount = 3,
                progressFraction = 0.5f,
                isFinished = false,
            ),
        )
        FakeHolder.playbackRepository.seedPosition(position)
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")
        val cardTag = "${HomeTags.CARD}.CONTINUE_LISTENING.LIBRIVOX.book1"

        composeRule.onNodeWithTag(cardTag)
            .performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.onNodeWithTag("$cardTag.removeMenu").assertExists()
        composeRule.onNodeWithTag("$cardTag.removeMenu").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun removedCardNeverReappearsOnItsOwn() {
        // Removal is stable: without an explicit restore, a settle window
        // never brings the card back (the snackbar timing out changes
        // nothing).
        val position = PlaybackPosition(
            book1.id, book1.source, "${book1.id}-ch2", 45_000, System.currentTimeMillis(),
        )
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book1,
                position = position,
                chapterIndex = 1,
                chapterCount = 3,
                progressFraction = 0.5f,
                isFinished = false,
            ),
        )
        FakeHolder.playbackRepository.seedPosition(position)
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")
        val cardTag = "${HomeTags.CARD}.CONTINUE_LISTENING.LIBRIVOX.book1"
        composeRule.onNodeWithTag("$cardTag.dismiss").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isEmpty()
        }
        composeRule.mainClock.advanceTimeBy(5_000)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isEmpty().let {
            check(it) { "the removed card reappeared on its own" }
        }
    }

    @Test
    fun balancedFeedIsFederated() {
        // Unified catalogue design 4: the Balanced lane composes the
        // enabled sources - one browse query merges both feeds. The feed loads
        // at launch; an enablement change re-runs it against the seeded maps.
        val iaBook = fakeBooks[1].copy(id = "ia1", source = BookSource.INTERNET_ARCHIVE)
        FakeHolder.bookRepository.perSourceBrowse = mapOf(
            BookSource.LIBRIVOX to listOf(book1),
            BookSource.INTERNET_ARCHIVE to listOf(iaBook),
        )
        kotlinx.coroutines.runBlocking {
            FakeHolder.settingsRepository.setEnabledSources(
                listOf("LIBRIVOX", "INTERNET_ARCHIVE"),
            )
        }
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced", timeoutMs = 8000)
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag(
                "${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.INTERNET_ARCHIVE.ia1",
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1").assertExists()
    }

    @Test
    fun miniPlayerShownOnHome() {
        // Phase 11 inverts the old "hidden on Home": the hero is gone, so the
        // mini-player is the Home control surface once a book is loaded.
        seedPosition(book1)
        composeRule.awaitTag(MiniPlayerTags.BAR)
    }
}