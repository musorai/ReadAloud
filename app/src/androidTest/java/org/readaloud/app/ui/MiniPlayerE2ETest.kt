// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.fakeBooks
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.service.PlaybackService
import org.readaloud.app.ui.screens.miniplayer.MiniPlayerTags
import org.readaloud.app.ui.screens.player.PlayerTags
import org.readaloud.app.ui.screens.search.SearchTags
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * E2E: persistent mini-player (Phase 8). Visible above the bottom bar whenever
 * a book is loaded and the current screen is neither Home nor the player.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class MiniPlayerE2ETest {
    companion object {
        /**
         * Tests in this class start the real PlaybackService; stop it after
         * the class so its queue cannot keep playing into the next class and
         * save positions into the shared fakes (a full-suite run saw a later
         * class's recommendation lane suppress a book this queue was still
         * playing).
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

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private val context: Context by lazy { ApplicationProvider.getApplicationContext() }
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Empties the shared service queue. The service deliberately outlives the
     * tests in this class, and earlier tests may have left a loaded queue; the
     * cold-start resume path (and the cold-open restore) only runs when the
     * queue is empty. Connecting a controller also binds the service when it
     * is not running, so the state is observable and clearable either way -
     * no stop/start race is introduced. The controller is created ON the main
     * thread (its handler thread must be main) and released afterwards.
     */
    private fun clearServiceQueue() {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val latch = CountDownLatch(1)
        val error = arrayOfNulls<Throwable>(1)
        val cleared = booleanArrayOf(false)
        mainHandler.post {
            try {
                val future = MediaController.Builder(context, token).buildAsync()
                future.addListener(
                    {
                        try {
                            val controller = future.get()
                            try {
                                controller.stop()
                                controller.clearMediaItems()
                                cleared[0] = controller.mediaItemCount == 0
                            } finally {
                                controller.release()
                            }
                        } catch (t: Throwable) {
                            error[0] = t
                        }
                        latch.countDown()
                    },
                    { it.run() }, // immediate executor; future already resolved
                )
            } catch (t: Throwable) {
                error[0] = t
                latch.countDown()
            }
        }
        check(latch.await(20, TimeUnit.SECONDS)) { "controller connection timed out" }
        error[0]?.let { throw it }
        check(cleared[0]) { "the service queue was not cleared" }
    }

    private fun seedPosition() {
        FakeHolder.playbackRepository.seedPosition(
            org.readaloud.app.domain.model.PlaybackPosition(
                bookId = "book1",
                bookSource = org.readaloud.app.domain.model.BookSource.LIBRIVOX,
                chapterId = "book1-ch1",
                positionMs = 30_000,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    private fun goToSearch() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
    }

    @Test
    fun hiddenWithoutLoadedBook() {
        goToSearch()
        composeRule.onNodeWithTag(MiniPlayerTags.BAR).assertDoesNotExist()
    }

    @Test
    fun visibleOnSearchWithLoadedBook() {
        seedPosition()
        goToSearch()
        composeRule.onNodeWithTag(MiniPlayerTags.BAR).assertExists()
        // Tagged title: the search results list also contains the same book, so a
        // text query alone would match two nodes. The title Text sits inside the
        // clickable bar, so its tag lives in the unmerged tree only.
        composeRule.onNodeWithTag(MiniPlayerTags.TITLE, useUnmergedTree = true)
            .assertTextEquals("Test Book One")
        composeRule.onNodeWithTag(MiniPlayerTags.PLAY_PAUSE).assertExists()
    }

    @Test
    fun tapOpensPlayer() {
        seedPosition()
        goToSearch()
        composeRule.onNodeWithTag(MiniPlayerTags.BAR).performClick()
        composeRule.awaitTag(PlayerTags.PLAY_PAUSE, timeoutMs = 10_000)
    }

    @Test
    fun hiddenOnPlayerScreen() {
        seedPosition()
        goToSearch()
        composeRule.onNodeWithTag(MiniPlayerTags.BAR).performClick()
        composeRule.awaitTag(PlayerTags.PLAY_PAUSE, timeoutMs = 10_000)
        // Player is immersive: no bottom bar, no mini-player
        composeRule.onNodeWithTag(MiniPlayerTags.BAR).assertDoesNotExist()
        composeRule.onNodeWithTag("nav.search").assertDoesNotExist()
    }

    @Test
    fun removedMostRecentShowsNothingWithoutSession() {
        // Design 4.5: the mini-player fallback identity is the most recent
        // NON-removed position; a removed book is never resurrected.
        val now = System.currentTimeMillis()
        FakeHolder.playbackRepository.seedPosition(
            PlaybackPosition(
                bookId = "book1",
                bookSource = BookSource.LIBRIVOX,
                chapterId = "book1-ch1",
                positionMs = 30_000,
                updatedAt = now,
                removedAt = now,
            ),
        )
        goToSearch()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(MiniPlayerTags.BAR).assertDoesNotExist()
    }

    @Test
    fun liveSessionKeepsRemovedBookVisible() {
        // Design 4.5 bullet 3: while a session is live the mini-player shows
        // the session's book regardless of removal state - the position
        // table's most-recent row would flip to the second book the moment
        // the session's book is removed.
        val now = System.currentTimeMillis()
        FakeHolder.playbackRepository.seedPosition(
            PlaybackPosition(
                "book1", BookSource.LIBRIVOX, "book1-ch1", 30_000,
                now - 10_000, removedAt = now - 5_000,
            ),
        )
        FakeHolder.playbackRepository.seedPosition(
            PlaybackPosition("book2", BookSource.AKNINGA, "book2-ch1", 10_000, now),
        )
        FakeHolder.playbackSessionHolder.set("book1", BookSource.LIBRIVOX)
        goToSearch()
        composeRule.onNodeWithTag(MiniPlayerTags.BAR).assertExists()
        composeRule.onNodeWithTag(MiniPlayerTags.TITLE, useUnmergedTree = true)
            .assertTextEquals("Test Book One")
    }

    @Test
    fun playPauseResumesTheSessionsBookNotTheMostRecent() {
        // Identity and position from the SAME resolved source (design 4.5):
        // the session's book (book1, removed) resumes - not the most-recent
        // table row (book2). The service's play-start choke point restores
        // the resolved book, which is the observable proof.
        val now = System.currentTimeMillis()
        FakeHolder.playbackRepository.seedPosition(
            PlaybackPosition(
                "book1", BookSource.LIBRIVOX, "book1-ch1", 30_000,
                now - 10_000, removedAt = now - 5_000,
            ),
        )
        FakeHolder.playbackRepository.seedPosition(
            PlaybackPosition("book2", BookSource.AKNINGA, "book2-ch1", 10_000, now),
        )
        FakeHolder.playbackSessionHolder.set("book1", BookSource.LIBRIVOX)
        // An empty queue makes the cold-start resume path deterministic
        // (earlier tests in this class may have left one loaded).
        clearServiceQueue()
        goToSearch()
        // The mini-player resolved to the session's book.
        composeRule.onNodeWithTag(MiniPlayerTags.TITLE, useUnmergedTree = true)
            .assertTextEquals("Test Book One")
        composeRule.onNodeWithTag(MiniPlayerTags.PLAY_PAUSE).performClick()
        // The play-start choke point restores the SESSION's book...
        composeRule.waitUntil(timeoutMillis = 10_000) {
            FakeHolder.playbackRepository.restoreCalls.contains("LIBRIVOX:book1")
        }
        // ...not the most-recent table row (the identity/position mix-up).
        val deadline = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < deadline &&
            !FakeHolder.playbackRepository.restoreCalls.contains("AKNINGA:book2")
        ) {
            Thread.sleep(100)
        }
        assertFalse(FakeHolder.playbackRepository.restoreCalls.contains("AKNINGA:book2"))
    }

    @Test
    fun coldOpenWithRemovedMostRecentRestoresNothing() {
        // Design 4.5: cold open takes identity and position from the ONE
        // most-recent row, and a removed book is never the restore target.
        // When it is removed, NOTHING is restored - the app does not
        // auto-play the second-most-recent book, which the listener did not
        // pick. (book2's details resolve through the fake's fallback, so a
        // fall-through WOULD reach the restore hook - the assertion is not
        // vacuous.)
        val now = System.currentTimeMillis()
        FakeHolder.playbackRepository.seedPosition(
            PlaybackPosition("book1", BookSource.LIBRIVOX, "book1-ch1", 30_000, now, removedAt = now),
        )
        FakeHolder.playbackRepository.seedPosition(
            PlaybackPosition("book2", BookSource.AKNINGA, "book2-ch1", 10_000, now - 10_000),
        )
        // An empty queue makes the cold-open restore run at all (a stale queue
        // from an earlier test would skip it and make the assertion vacuous).
        clearServiceQueue()
        goToSearch()
        // The mini-player fallback shows the most recent ACTIVE book (book2).
        composeRule.onNodeWithTag(MiniPlayerTags.TITLE, useUnmergedTree = true)
            .assertTextEquals("Тестовая книга Два")
        // Open the player with an empty queue: the cold-open restore runs.
        composeRule.onNodeWithTag(MiniPlayerTags.BAR).performClick()
        composeRule.awaitTag(PlayerTags.PLAY_PAUSE, timeoutMs = 10_000)
        // Give a (wrong) restore its chance, then assert none fired.
        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline &&
            FakeHolder.playbackRepository.restoreCalls.isEmpty()
        ) {
            Thread.sleep(100)
        }
        assertTrue(FakeHolder.playbackRepository.restoreCalls.isEmpty())
    }

    @Test
    fun playPauseButtonOnMiniPlayer() {
        seedPosition()
        goToSearch()
        composeRule.onNodeWithTag(MiniPlayerTags.PLAY_PAUSE).assertExists()
        // Tapping it must not crash (queue empty -> restarts last book via fake)
        composeRule.onNodeWithTag(MiniPlayerTags.PLAY_PAUSE).performClick()
        composeRule.onNodeWithTag(MiniPlayerTags.BAR).assertExists()
    }
}