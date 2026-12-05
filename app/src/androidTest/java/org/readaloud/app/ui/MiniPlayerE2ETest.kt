package org.readaloud.app.ui

import androidx.compose.ui.test.assertTextEquals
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
import org.readaloud.app.ui.screens.miniplayer.MiniPlayerTags
import org.readaloud.app.ui.screens.player.PlayerTags
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * E2E: persistent mini-player (Phase 8). Visible above the bottom bar whenever
 * a book is loaded and the current screen is neither Home nor the player.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class MiniPlayerE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = androidx.test.rule.GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS
    )

    @Before
    fun setup() {
        FakeHolder.reset()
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
        composeRule.awaitTag(SearchTags.FIELD)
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
    fun playPauseButtonOnMiniPlayer() {
        seedPosition()
        goToSearch()
        composeRule.onNodeWithTag(MiniPlayerTags.PLAY_PAUSE).assertExists()
        // Tapping it must not crash (queue empty -> restarts last book via fake)
        composeRule.onNodeWithTag(MiniPlayerTags.PLAY_PAUSE).performClick()
        composeRule.onNodeWithTag(MiniPlayerTags.BAR).assertExists()
    }
}