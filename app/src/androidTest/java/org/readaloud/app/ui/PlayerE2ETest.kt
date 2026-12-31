// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.discovery.DiscoveryBookTags
import org.readaloud.app.ui.screens.player.PlayerTags
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.settings.SourcePriorityTags
import org.readaloud.app.ui.screens.settings.SettingsTags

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

    /** The player requests POST_NOTIFICATIONS on open (plan Task 3.1). */
    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    private val context: android.content.Context by lazy {
        androidx.test.core.app.ApplicationProvider.getApplicationContext()
    }

    @Before
    fun setup() {
        FakeHolder.reset()
        val instrumentationContext =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context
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
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextClearance()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test Book")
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

    /**
     * H1: the slider keeps a LOCAL drag value and seeks in
     * onValueChangeFinished. The truth is read from a CONNECTED CONTROLLER
     * (F2 review finding 16), not from the slider's own semantics: seek to a
     * known 0 first, tap ~80% of the bar, and the controller position must
     * land near 80% of the 3000ms track (~2400ms).
     */
    @Test
    fun draggingTheSliderSeeksToTheDraggedPosition() {
        openPlayer()
        val controller = connectController()
        try {
            composeRule.waitUntil(timeoutMillis = 10_000) {
                readOnController(controller) {
                    it.mediaItemCount > 0 && it.getMediaItemAt(0).mediaId == "book1-ch1"
                }
            }

            // The 3-second clip may have ended while the player and controller
            // connected. Restart chapter 1 so the UI click below must pause,
            // rather than resume a clip that has already finished.
            readOnController(controller) {
                it.seekTo(0, 0)
                it.prepare()
                it.play()
            }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                readOnController(controller) {
                    it.currentMediaItem?.mediaId == "book1-ch1" && it.playWhenReady && it.isPlaying
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(PlayerTags.PLAY_PAUSE).performClick()

            // This controller is independent of the ViewModel's controller:
            // wait for the SESSION pause, not the sending controller's
            // optimistic mirror or Compose idleness, before moving position.
            composeRule.waitUntil(timeoutMillis = 10_000) {
                readOnController(controller) { !it.playWhenReady && !it.isPlaying }
            }

            // Baseline: position 0, set through a controller.
            readOnController(controller) { it.seekTo(0) }
            // Near-zero baseline: on a 3s clip controller position advances past 0ms
            // in milliseconds if a pause echo is still settling, so never assert == 0L.
            composeRule.waitUntil(timeoutMillis = 5_000) {
                readOnController(controller) { it.currentPosition } <= 500L
            }

            // H1: a tap on the track is a drag to that position; the seek happens
            // in onValueChangeFinished. Tap ~80% of the bar.
            composeRule.onNodeWithTag(PlayerTags.SEEK_BAR)
                .performTouchInput { click(center.copy(x = width * 0.8f)) }
            composeRule.waitUntil(timeoutMillis = 5_000) {
                readOnController(controller) { it.currentPosition } in 2_000L..2_700L
            }
            val position = readOnController(controller) { it.currentPosition }
            assertTrue("expected the seek to land near 80% (~2400ms), was $position", position in 2_000L..2_700L)
        } finally {
            readOnController(controller) { it.release() }
        }
    }

    /** The test's own controller connection (created and touched on main). */
    private fun connectController(): androidx.media3.session.MediaController {
        val latch = java.util.concurrent.CountDownLatch(1)
        val holder = arrayOfNulls<androidx.media3.session.MediaController>(1)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        handler.post {
            try {
                val token = androidx.media3.session.SessionToken(
                    context,
                    android.content.ComponentName(context, org.readaloud.app.service.PlaybackService::class.java),
                )
                val future = androidx.media3.session.MediaController.Builder(context, token).buildAsync()
                future.addListener(
                    {
                        holder[0] = runCatching { future.get() }.getOrNull()
                        latch.countDown()
                    },
                    { it.run() },
                )
            } catch (t: Throwable) {
                latch.countDown()
            }
        }
        check(latch.await(20, java.util.concurrent.TimeUnit.SECONDS)) { "controller connection timed out" }
        return holder[0] ?: error("controller is null")
    }

    /** Runs [block] on the controller's thread and returns its value. */
    private fun <T> readOnController(
        controller: androidx.media3.session.MediaController,
        block: (androidx.media3.session.MediaController) -> T,
    ): T {
        var result: Result<T>? = null
        val done = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            result = runCatching { block(controller) }
            done.countDown()
        }
        check(done.await(15, java.util.concurrent.TimeUnit.SECONDS)) { "controller read timed out" }
        return result!!.getOrThrow()
    }

    @Test
    fun connectAndCheckWaitsForConsentAndKeepsTheSelectedProvider() {
        val repository = FakeHolder.bookRepository
        val details = checkNotNull(repository.detailsToReturn)
        val first = details.book.copy(workKey = "OL123W")
        val other = first.copy(id = "shop-edition", source = BookSource.LITRES)
        repository.detailsToReturn = details.copy(book = first)
        FakeHolder.settingsRepository.state.value = FakeHolder.settingsRepository.state.value.copy(
            enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.LITRES.name),
        )
        runBlocking {
            val dao = FakeHolder.database.bookDao()
            dao.insertOrIgnore(first.toEntity())
            dao.insertOrIgnore(other.toEntity())
        }

        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextClearance()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test Book")
        val result = "${SearchTags.RESULT_ROW}.LIBRIVOX.${first.id}"
        composeRule.awaitTag(result)
        composeRule.onNodeWithTag(result).performClick()
        composeRule.awaitTag(BookDetailTags.WHERE_TO_LISTEN)
        composeRule.onNodeWithTag(BookDetailTags.WHERE_TO_LISTEN).performScrollTo().performClick()
        val connect = "${DiscoveryBookTags.CONNECT}.LITRES.${other.id}"
        composeRule.awaitTag(connect)
        composeRule.onNodeWithTag(connect).performClick()
        composeRule.onNodeWithTag(SettingsTags.LITRES_SIGN_IN).assertDoesNotExist()
        composeRule.onNodeWithTag(DiscoveryBookTags.CONNECT_CANCEL).performClick()
        composeRule.onNodeWithTag(DiscoveryBookTags.TITLE).assertExists()
        assertTrue(repository.detailsCalls.none { it == "LITRES:shop-edition" })

        composeRule.onNodeWithTag(connect).performClick()
        composeRule.onNodeWithTag(DiscoveryBookTags.CONNECT_CONTINUE).performClick()
        composeRule.awaitTag(SettingsTags.LITRES_SIGN_IN)
        composeRule.onNodeWithTag(SettingsTags.YANDEX_SIGN_IN).assertDoesNotExist()
        assertTrue(repository.detailsCalls.none { it == "LITRES:shop-edition" })
    }

    @Test
    fun whereToListenPlaysTheSelectedNarrationAtItsSavedChapter() {
        val repository = FakeHolder.bookRepository
        val details = checkNotNull(repository.detailsToReturn)
        val first = details.book.copy(
            workKey = "OL123W", narrator = "First reader", durationMs = 564 * 60_000L,
        )
        val second = first.copy(
            id = "another-narration", narrator = "Second reader", durationMs = 612 * 60_000L,
        )
        repository.perSourceSearch = mapOf(BookSource.LIBRIVOX to listOf(second, first))
        val secondChapters = details.chapters.map { chapter ->
            chapter.copy(id = "${second.id}-ch${chapter.position}", bookId = second.id)
        }
        repository.detailsDelegate = object : BookRepository by repository {
            override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails =
                when (bookId to source) {
                    first.id to first.source -> details.copy(book = first)
                    second.id to second.source -> BookDetails(second, secondChapters)
                    else -> error("Unexpected recording $source:$bookId")
                }
        }
        runBlocking {
            val dao = FakeHolder.database.bookDao()
            dao.insertOrIgnore(first.toEntity())
            dao.insertOrIgnore(second.toEntity())
        }
        FakeHolder.playbackRepository.seedPosition(
            PlaybackPosition(second.id, second.source, secondChapters[1].id, 1_200, System.currentTimeMillis()),
        )

        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test Book")
        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).performClick()
        val durationFilter = "${SearchTags.DURATION_CHIP}.MEDIUM"
        composeRule.onNodeWithTag(durationFilter).performScrollTo().performClick()
        composeRule.onNodeWithTag(SearchTags.SHELF_DONE).performScrollTo().performClick()

        val result = "${SearchTags.RESULT_ROW}.LIBRIVOX.${first.id}"
        val firstAction = "${DiscoveryBookTags.OFFER_ACTION}.LIBRIVOX.${first.id}"
        val secondAction = "${DiscoveryBookTags.OFFER_ACTION}.LIBRIVOX.${second.id}"
        repeat(2) { visit ->
            composeRule.awaitTag(result)
            composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.${second.id}").assertDoesNotExist()
            composeRule.onNodeWithTag(result).performClick()
            composeRule.awaitTag(BookDetailTags.WHERE_TO_LISTEN)
            composeRule.onNodeWithTag(BookDetailTags.WHERE_TO_LISTEN).performScrollTo().performClick()
            composeRule.awaitTag(DiscoveryBookTags.OUTSIDE_FILTERS)
            if (visit == 0) {
                composeRule.onNodeWithTag(DiscoveryBookTags.MANAGE_SOURCES).performClick()
                composeRule.awaitTag("${SettingsTags.SOURCE_TOGGLE}.LIBRIVOX")
                composeRule.onNodeWithTag("nav.back").performClick()
                composeRule.awaitTag(DiscoveryBookTags.OUTSIDE_FILTERS)
                composeRule.onNodeWithTag(DiscoveryBookTags.SOURCE_PRIORITY).performClick()
                repeat(2) { composeRule.onNodeWithTag("${SourcePriorityTags.UP}.FREE").performClick() }
                composeRule.onNodeWithTag("nav.back").performClick()
                composeRule.awaitTag(DiscoveryBookTags.OUTSIDE_FILTERS)
            }
            val firstY = composeRule.onNodeWithTag(firstAction).fetchSemanticsNode().boundsInRoot.top
            val secondY = composeRule.onNodeWithTag(secondAction).fetchSemanticsNode().boundsInRoot.top
            assertTrue(firstY < secondY)
            if (visit == 0) {
                composeRule.onNodeWithTag("nav.back").performClick()
                composeRule.onNodeWithTag("nav.back").performClick()
            }
        }
        composeRule.onNodeWithTag(secondAction).performClick()

        val controller = connectController()
        try {
            composeRule.waitUntil(timeoutMillis = 5_000) {
                readOnController(controller) {
                    it.currentMediaItem?.mediaId == secondChapters[1].id && it.currentPosition >= 1_200
                }
            }
        } finally {
            readOnController(controller) { it.release() }
        }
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
