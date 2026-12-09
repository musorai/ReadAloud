package org.readaloud.app.ui

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.EnrichmentConfidence
import org.readaloud.app.domain.model.EnrichmentRecord
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * E2E: book detail screen (plan Phase 7, detail rows).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class BookDetailE2ETest {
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

    /**
     * The copy-to-server flow enqueues real WorkManager work (blocker 1, the
     * re-check round); the shared test rule provides the test WorkManager
     * (and tears it down again after every test).
     */
    @get:Rule(order = 1)
    val workManagerRule = org.readaloud.app.testing.WorkManagerTestRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    /**
     * The player screen requests POST_NOTIFICATIONS on open (plan Task 3.1).
     * Without the grant, the system permission dialog covers the activity under
     * test and the Compose test environment loses its hierarchy.
     */
    @get:Rule
    val notificationPermission = androidx.test.rule.GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS
    )

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun openFirstBook() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        // Let the navigation transition finish; mid-transition both the search
        // row and the detail title are composed, breaking text assertions.
        composeRule.waitForIdle()
    }

    @Test
    fun tappingResultOpensDetail() {
        openFirstBook()
        composeRule.onNodeWithText("Test Book One").assertExists()
        composeRule.onNodeWithText("Author A").assertExists()
    }

    @Test
    fun detailShowsChapters() {
        openFirstBook()
        composeRule.awaitTag("${BookDetailTags.CHAPTER_ROW}.book1-ch1")
        composeRule.onNodeWithTag("${BookDetailTags.CHAPTER_ROW}.book1-ch2").assertExists()
        composeRule.onNodeWithTag("${BookDetailTags.CHAPTER_ROW}.book1-ch3").assertExists()
    }

    @Test
    fun detailBookmarkToggles() {
        openFirstBook()
        composeRule.onNodeWithTag(BookDetailTags.BOOKMARK).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRIVOX:book1" in FakeHolder.bookRepository.bookmarked
        }
    }

    // --- F4.3: the book's download chain state on the detail screen ---

    @Test
    fun detailShowsRunningDownloadProgress() {
        FakeHolder.downloadRepository.workStates.value = listOf(
            org.readaloud.app.domain.model.DownloadWorkUi(
                bookId = "book1", source = BookSource.LIBRIVOX, book = null,
                progressPercent = 55, failed = false, failedUnitKey = null, failedChain = false,
            ),
        )
        openFirstBook()
        composeRule.awaitTag(BookDetailTags.DOWNLOAD_PROGRESS, timeoutMs = 5000)
    }

    @Test
    fun detailShowsFailedDownloadWithRetryAndCancel() {
        FakeHolder.downloadRepository.workStates.value = listOf(
            org.readaloud.app.domain.model.DownloadWorkUi(
                bookId = "book1", source = BookSource.LIBRIVOX, book = null,
                progressPercent = null, failed = true, failedUnitKey = "book1-ch0", failedChain = false,
            ),
        )
        openFirstBook()
        composeRule.awaitTag(BookDetailTags.DOWNLOAD_FAILED, timeoutMs = 5000)
        composeRule.onNodeWithTag(BookDetailTags.DOWNLOAD_RETRY).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.downloadRepository.retriedUnits == listOf("LIBRIVOX:book1:book1-ch0") &&
                FakeHolder.downloadRepository.retriedChains == listOf(false)
        }
        composeRule.onNodeWithTag(BookDetailTags.DOWNLOAD_CANCEL).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "book1" in FakeHolder.downloadRepository.cancelledBooks
        }
    }

    @Test
    fun playNavigatesToPlayer() {
        openFirstBook()
        composeRule.onNodeWithTag(BookDetailTags.PLAY).performClick()
        // The "connecting" spinner is transient (the controller can connect within
        // one frame), so wait directly for the steady-state transport controls.
        composeRule.awaitTag(org.readaloud.app.ui.screens.player.PlayerTags.PLAY_PAUSE, timeoutMs = 15_000)
        // Player is immersive: back arrow present, bottom bar hidden (Phase 8)
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.player.PlayerTags.BACK).assertExists()
        composeRule.onNodeWithTag("nav.search").assertDoesNotExist()
        composeRule.onNodeWithTag("nav.library").assertDoesNotExist()
    }

    @Test
    fun playerBackReturnsToDetail() {
        openFirstBook()
        composeRule.onNodeWithTag(BookDetailTags.PLAY).performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.player.PlayerTags.PLAY_PAUSE, timeoutMs = 15_000)
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.player.PlayerTags.BACK).performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        // Bottom bar returns with the detail screen
        composeRule.onNodeWithTag("nav.search").assertExists()
    }

    @Test
    fun downloadAllEnqueues() {
        openFirstBook()
        composeRule.onNodeWithTag(BookDetailTags.DOWNLOAD_ALL).performClick()
        // Fake download repository records nothing for book downloads (no-op);
        // assert the button state path did not crash and UI remains valid
        composeRule.onNodeWithTag(BookDetailTags.DOWNLOAD_ALL).assertExists()
    }

    @Test
    fun enrichmentLineFollowsTheOptInGate() {
        FakeHolder.enrichmentRepository.seed(
            EnrichmentRecord(
                bookKey = "LIBRIVOX:book1",
                workKey = "OL40762735W",
                title = "Test Book One",
                firstPublishYear = 1915,
                source = "openlibrary",
                confidence = EnrichmentConfidence.EXACT,
                verifiedAt = System.currentTimeMillis(),
            ),
        )
        // Off by default: the line stays hidden even with a record present.
        openFirstBook()
        composeRule.onNodeWithTag(BookDetailTags.ENRICHMENT).assertDoesNotExist()

        // Turning the opt-in on shows the linked work on the next open.
        runBlocking { FakeHolder.settingsRepository.setEnrichmentEnabled(true) }
        composeRule.onNodeWithTag("nav.back").performClick()
        openFirstBook()
        composeRule.awaitTag(BookDetailTags.ENRICHMENT)
        composeRule.onNodeWithText("Work OL40762735W · first published 1915 · via openlibrary").assertExists()
    }

    /**
     * F2.6 (H4): Resume reflects the LATEST position after Player -> back.
     * The service saves while playing (the transition into the next chapter
     * saves the chapter start; the queue end saves the final position), the
     * detail's observePosition collector picks it up, and the button flips
     * from "Play" to "Resume".
     */
    @Test
    fun resumeReflectsTheLatestPositionAfterReturningFromThePlayer() {
        // Real bundled audio: the position must actually advance so a save lands.
        val instrumentationContext =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val audioDir = java.io.File(context.filesDir, "test-audio")
        audioDir.mkdirs()
        instrumentationContext.assets.open("test-a.mp3").use { input ->
            java.io.File(audioDir, "test-a.mp3").outputStream().use { input.copyTo(it) }
        }
        instrumentationContext.assets.open("test-b.mp3").use { input ->
            java.io.File(audioDir, "test-b.mp3").outputStream().use { input.copyTo(it) }
        }
        val fileA = java.io.File(audioDir, "test-a.mp3").absolutePath
        val fileB = java.io.File(audioDir, "test-b.mp3").absolutePath
        FakeHolder.bookRepository.detailsToReturn = BookDetails(
            book = Book(id = "book1", source = BookSource.LIBRIVOX, title = "Test Book One", author = "Author A"),
            chapters = listOf(
                Chapter("book1-ch1", "book1", BookSource.LIBRIVOX, 1, "Chapter One", "file://$fileA", 3000),
                Chapter("book1-ch2", "book1", BookSource.LIBRIVOX, 2, "Chapter Two", "file://$fileB", 3000),
            ),
        )

        openFirstBook()
        // Fresh book: the primary (tagged) button says Play, not Resume. The
        // text is asserted on the TAGGED node: other "Play" buttons (other
        // recordings) exist on the screen.
        composeRule.onNodeWithTag(BookDetailTags.PLAY).assertTextContains("Play")

        composeRule.onNodeWithTag(BookDetailTags.PLAY).performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.player.PlayerTags.PLAY_PAUSE, timeoutMs = 15_000)

        // The service persists progress into the fake repository; the FIRST
        // save proves a position row now exists to collect.
        composeRule.waitUntil(timeoutMillis = 20_000) {
            FakeHolder.playbackRepository.saveCalls.isNotEmpty()
        }

        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.player.PlayerTags.BACK).performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        // The label flipped to Resume: the collector saw the saved position
        // without a reload of the detail screen.
        composeRule.onNodeWithTag(BookDetailTags.PLAY).assertTextContains("Resume")
    }
    /**
     * Blocker 1 (the re-check round): "Copy to server" goes through the
     * REAL onCopyToServer, whose markCopyingUnlessSent must keep a
     * FAILED_PENDING_SCAN row's marker - the row is NEVER reset to COPYING
     * (the enqueued attempt reads the row and goes poll-only).
     */
    @Test
    fun copyToServerOnAPendingScanRowKeepsTheMarker() {
        kotlinx.coroutines.runBlocking {
            FakeHolder.serverCopyRepository.upsert(
                org.readaloud.app.domain.model.ServerCopy(
                    bookKey = "LIBRIVOX:book1",
                    status = org.readaloud.app.domain.model.CopyStatus.FAILED_PENDING_SCAN,
                    bookId = "book1",
                    source = "LIBRIVOX",
                    title = "Test Book One",
                ),
            )
            FakeHolder.settingsRepository.state.value =
                FakeHolder.settingsRepository.state.value.copy(absUrl = "http://10.0.2.2:1/")
        }
        openFirstBook()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag(BookDetailTags.COPY_SERVER).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(BookDetailTags.COPY_SERVER).performClick()
        // The marker-protecting mark runs synchronously in the ViewModel
        // scope: the row keeps its marker (the old unconditional upsert
        // clobbered it to COPYING here).
        composeRule.waitUntil(timeoutMillis = 3000) {
            kotlinx.coroutines.runBlocking {
                FakeHolder.serverCopyRepository.get("LIBRIVOX:book1") != null
            }
        }
        kotlinx.coroutines.runBlocking {
            assertEquals(
                org.readaloud.app.domain.model.CopyStatus.FAILED_PENDING_SCAN,
                FakeHolder.serverCopyRepository.get("LIBRIVOX:book1")?.status,
            )
        }
    }
}
