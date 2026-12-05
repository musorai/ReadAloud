package org.readaloud.app.ui

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * E2E: Home tab (Phase 8) - hero card, continue-listening list, new releases.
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
    fun emptyHeroShownWithoutPosition() {
        composeRule.onNodeWithTag(HomeTags.EMPTY).assertExists()
        composeRule.onNodeWithText("Nothing playing").assertExists()
        composeRule.onNodeWithTag(HomeTags.BROWSE_BUTTON).assertExists()
    }

    @Test
    fun browseButtonSwitchesToSearch() {
        composeRule.onNodeWithTag(HomeTags.BROWSE_BUTTON).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
    }

    @Test
    fun newReleasesShownFromPreferredSource() {
        composeRule.onNodeWithTag(HomeTags.NEW_RELEASES_SECTION).assertExists()
        composeRule.onNodeWithTag("${HomeTags.NEW_RELEASE_CARD}.LIBRIVOX.book1").assertExists()
    }

    @Test
    fun newReleaseTapOpensDetail() {
        composeRule.onNodeWithTag("${HomeTags.NEW_RELEASE_CARD}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE)
    }

    @Test
    fun heroShownWithSeededPosition() {
        seedPosition(book1)
        composeRule.onNodeWithTag(HomeTags.HERO).assertExists()
        // Title lives inside a clickable (merged tree absorbs inner tags)
        composeRule.onNodeWithTag(HomeTags.HERO_TITLE, useUnmergedTree = true)
            .assertTextEquals("Test Book One")
        composeRule.onNodeWithTag(HomeTags.HERO_PLAY_PAUSE).assertExists()
        composeRule.onNodeWithTag(HomeTags.HERO_SKIP_BACK).assertExists()
        composeRule.onNodeWithTag(HomeTags.HERO_SKIP_FORWARD).assertExists()
        composeRule.onNodeWithTag(HomeTags.HERO_SEEK).assertExists()
    }

    @Test
    fun heroChapterLabelShown() {
        seedPosition(book1)
        // Fake chapters: book1-ch1 is index 0 of 3. The label is inside a
        // clickable Column, so query the unmerged tree.
        composeRule.onNodeWithTag(HomeTags.HERO_CHAPTER_LABEL, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Chapter 1 of 3").assertExists()
    }

    @Test
    fun continueListShownAndTapOpensPlayer() {
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book1,
                position = PlaybackPosition(book1.id, book1.source, "${book1.id}-ch2", 45_000, System.currentTimeMillis()),
                chapterIndex = 1,
                chapterCount = 3,
                progressFraction = 0.5f,
                isFinished = false,
            )
        )
        composeRule.onNodeWithTag("${HomeTags.CONTINUE_ROW}.LIBRIVOX.book1").assertExists()
        composeRule.onNodeWithTag("${HomeTags.CONTINUE_ROW}.LIBRIVOX.book1").performClick()
        // Tap resumes and opens the full player
        composeRule.awaitTag(org.readaloud.app.ui.screens.player.PlayerTags.PLAY_PAUSE, timeoutMs = 10_000)
    }

    @Test
    fun miniPlayerHiddenOnHome() {
        seedPosition(book1)
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.miniplayer.MiniPlayerTags.BAR).assertDoesNotExist()
    }
}