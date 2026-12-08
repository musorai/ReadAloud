package org.readaloud.app.ui

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.player.PlayerTags
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * E2E: player controls (review remediation plan F2.7/F2.9, H1/H2).
 *
 * - the seek slider keeps a LOCAL drag value and seeks to it in
 *   onValueChangeFinished (H1: the drag must not be fought by the position
 *   poll, and the release must land the seek);
 * - chapter rows are clickable, select the chapter and close the sheet (H2).
 *
 * Unlike the other player E2Es, playback runs against REAL bundled MP3s
 * (file://), so the position actually moves and the seek is measurable.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class PlayerE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    /** The player requests POST_NOTIFICATIONS on open (plan Task 3.1). */
    @get:Rule
    val notificationPermission = androidx.test.rule.GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS
    )

    @Before
    fun setup() {
        FakeHolder.reset()
        val instrumentationContext =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val audioDir = File(context.filesDir, "test-audio")
        audioDir.mkdirs()
        instrumentationContext.assets.open("test-a.mp3").use { input ->
            File(audioDir, "test-a.mp3").outputStream().use { input.copyTo(it) }
        }
        instrumentationContext.assets.open("test-b.mp3").use { input ->
            File(audioDir, "test-b.mp3").outputStream().use { input.copyTo(it) }
        }
        val fileA = File(audioDir, "test-a.mp3").absolutePath
        val fileB = File(audioDir, "test-b.mp3").absolutePath
        FakeHolder.bookRepository.detailsToReturn = BookDetails(
            book = Book(id = "book1", source = BookSource.LIBRIVOX, title = "Test Book One", author = "Author A"),
            chapters = listOf(
                Chapter("book1-ch1", "book1", BookSource.LIBRIVOX, 1, "Chapter One", "file://$fileA", 3000),
                Chapter("book1-ch2", "book1", BookSource.LIBRIVOX, 2, "Chapter Two", "file://$fileB", 3000),
            ),
        )
    }

    /** Search -> first result -> detail -> Play. The player route carries the request. */
    private fun openPlayer() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        composeRule.onNodeWithTag(BookDetailTags.PLAY).performClick()
        composeRule.awaitTag(PlayerTags.PLAY_PAUSE, timeoutMs = 15_000)
        composeRule.waitForIdle()
    }

    /** Slider value as reported by its semantics (the poll-refreshed UI position). */
    private fun sliderValue(): Float? =
        composeRule.onNodeWithTag(PlayerTags.SEEK_BAR)
            .fetchSemanticsNode()
            .config
            .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo)
            ?.current

    @Test
    fun draggingTheSliderSeeksToTheDraggedPosition() {
        openPlayer()
        // Pause first: a playing 3-second track would move under the drag and
        // blur the assertion. The pause mirrors optimistically on the
        // controller, so no wait for a session echo is needed.
        composeRule.onNodeWithTag(PlayerTags.PLAY_PAUSE).performClick()
        composeRule.waitForIdle()

        // H1: a tap on the track is a drag to that position; the seek happens
        // in onValueChangeFinished. Tap the CENTER: ~1500ms of the 3000ms bar.
        composeRule.onNodeWithTag(PlayerTags.SEEK_BAR).performTouchInput { click(center) }
        // The 500ms position poll refreshes the slider from the controller.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            val value = sliderValue()
            value != null && value >= 1200f && value <= 1800f
        }
        val value = sliderValue()
        assertNotNull(value)
        assertTrue("expected the seek to land near the middle, was $value", value!! in 1200f..1800f)
    }

    @Test
    fun chapterRowTapJumpsToTheChapterAndClosesTheSheet() {
        openPlayer()

        composeRule.onNodeWithTag(PlayerTags.CHAPTERS_BUTTON).performClick()
        composeRule.awaitTag("${PlayerTags.CHAPTER_OPTION}.0")

        // H2: rows are clickable; the tap selects the chapter and closes the
        // sheet (the merged tree carries the Row's tag, since the tag sits on
        // the clickable node itself).
        composeRule.onNodeWithTag("${PlayerTags.CHAPTER_OPTION}.1").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("${PlayerTags.CHAPTER_OPTION}.1")
                .fetchSemanticsNodes().isEmpty()
        }        // The chapter label now names chapter 2 ("Chapter %1$d of %2$d: %3$s").
        composeRule.onNodeWithTag(PlayerTags.CHAPTER_LABEL)
            .assertTextContains("2 of 2", substring = true)
    }

    @Test
    fun chapterSheetStillListsAllChapters() {
        openPlayer()
        composeRule.onNodeWithTag(PlayerTags.CHAPTERS_BUTTON).performClick()
        composeRule.awaitTag("${PlayerTags.CHAPTER_OPTION}.0")
        composeRule.onNodeWithTag("${PlayerTags.CHAPTER_OPTION}.1").assertExists()
    }
}
