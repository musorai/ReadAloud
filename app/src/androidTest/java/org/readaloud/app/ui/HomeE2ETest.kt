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
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.fakeBooks
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.miniplayer.MiniPlayerTags

/**
 * E2E: Home tab (Phase 11 shelf redesign). The hero card is gone; Home is a stack
 * of lanes (Continue Listening, Recently Available) rendered with the shared book
 * card, and the mini-player is the persistent control surface for the current book.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class HomeE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = androidx.test.rule.GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS
    )

    private val book1: Book = fakeBooks[0]

    @Before
    fun setup() {
        FakeHolder.reset()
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
    fun coldStartShowsRecentlyAvailableLane() {
        // No history: the discovery lane (Recently Available) appears, not a
        // "nothing playing" hero. The fake feed serves book1 on page 0.
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.RECENTLY_AVAILABLE")
        composeRule.onNodeWithTag("${HomeTags.CARD}.RECENTLY_AVAILABLE.LIBRIVOX.book1").assertExists()
    }

    @Test
    fun recentlyAvailableTapOpensDetail() {
        composeRule.awaitTag("${HomeTags.CARD}.RECENTLY_AVAILABLE.LIBRIVOX.book1")
        composeRule.onNodeWithTag("${HomeTags.CARD}.RECENTLY_AVAILABLE.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE)
    }

    @Test
    fun continueLaneHiddenWithoutProgress() {
        // Wait for the discovery lane so the feed has settled, then assert the
        // Continue Listening lane is absent with no saved progress.
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.RECENTLY_AVAILABLE")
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
    fun miniPlayerShownOnHome() {
        // Phase 11 inverts the old "hidden on Home": the hero is gone, so the
        // mini-player is the Home control surface once a book is loaded.
        seedPosition(book1)
        composeRule.awaitTag(MiniPlayerTags.BAR)
    }
}