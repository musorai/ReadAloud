package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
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
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.domain.model.ServerCopy
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import org.readaloud.app.testing.fakeBooks
import org.readaloud.app.ui.screens.library.LibraryTags

/**
 * E2E: server badges on library rows and the copy-job queue in the
 * Downloaded tab (Phase 9 Task 9.5).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class LibraryAbsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    /**
     * F0.3 isolation: the WorkManager comes from the shared test rule, which
     * tears it down again after every test. The previous on-demand manual
     * initialization here left the instance installed for the whole process,
     * and [org.readaloud.app.testing.WorkManagerTestRuleIsolationTest] then
     * failed whenever it ran after this class.
     */
    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    @Test
    fun copiedBookShowsServerBadge() {
        val book = fakeBooks.first()
        kotlinx.coroutines.runBlocking {
            FakeHolder.bookRepository.setBookmarked(book, true)
            FakeHolder.serverCopyRepository.upsert(
                ServerCopy(
                    bookKey = "LIBRIVOX:${book.id}",
                    status = CopyStatus.COPIED,
                    bookId = book.id,
                    source = book.source.name,
                    title = book.title,
                    author = book.author,
                ),
            )
        }
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("${LibraryTags.SERVER_BADGE}.LIBRIVOX:${book.id}")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun copyQueueListsJobsAndCancelRemovesRow() {
        kotlinx.coroutines.runBlocking {
            FakeHolder.serverCopyRepository.upsert(
                ServerCopy(
                    bookKey = "LIBRIVOX:book2",
                    status = CopyStatus.COPYING,
                    bookId = "book2",
                    source = "LIBRIVOX",
                    title = "Second Book",
                ),
            )
        }
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("library.copyJob.LIBRIVOX:book2")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library.copyJobCancel.LIBRIVOX:book2").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.serverCopyRepository.copies.value.isEmpty()
        }
    }

    /**
     * F4.9: the copy queue NAMES the failure reason - a FAILED_FORBIDDEN job
     * shows the server-refused label, not a bare "Copy failed"; the Retry
     * affordance stays available for the renamed statuses.
     */
    @Test
    fun copyQueueNamesTheFailureReason() {
        kotlinx.coroutines.runBlocking {
            FakeHolder.serverCopyRepository.upsert(
                ServerCopy(
                    bookKey = "LIBRIVOX:book2",
                    status = CopyStatus.FAILED_FORBIDDEN,
                    bookId = "book2",
                    source = "LIBRIVOX",
                    title = "Second Book",
                ),
            )
        }
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("library.copyJob.LIBRIVOX:book2")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library.copyJob.LIBRIVOX:book2").assertExists()
        // The named reason (en): the server-refused label.
        composeRule.onNodeWithText(
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .targetContext.getString(org.readaloud.app.R.string.abs_failed_forbidden),
        ).assertExists()
        // Retry stays available for the renamed failure.
        composeRule.onNodeWithTag("library.copyJobRetry.LIBRIVOX:book2").assertExists()
    }

    /**
     * F4.9 (M20): "Waiting for Wi-Fi" is LIVE - the queue combines the copy
     * jobs with the settings and the network flow, so a gated COPYING job
     * shows "Waiting for Wi-Fi" while the network is metered and flips to
     * "Copying to server…" when Wi-Fi returns (and back when it drops).
     */
    @Test
    fun waitingForWifiShowsAndClearsLive() {
        kotlinx.coroutines.runBlocking {
            FakeHolder.serverCopyRepository.upsert(
                ServerCopy(
                    bookKey = "LIBRIVOX:book2",
                    status = CopyStatus.COPYING,
                    bookId = "book2",
                    source = "LIBRIVOX",
                    title = "Second Book",
                ),
            )
            FakeHolder.settingsRepository.state.value =
                FakeHolder.settingsRepository.state.value.copy(absWifiOnly = true)
            // The copy's WORK ITEM must exist (ENQUEUED under the unmet
            // constraint): the "Waiting for Wi-Fi" label derives from it (M8).
            org.readaloud.app.data.download.AbsCopyWorker.enqueue(
                context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext,
                bookKey = "LIBRIVOX:book2",
                bookId = "book2",
                source = "LIBRIVOX",
                title = "Second Book",
                author = "",
                keepLocal = false,
                wifiOnly = true,
            )
        }
        FakeHolder.wifiOn.value = false
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("library.copyJob.LIBRIVOX:book2")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .targetContext.getString(org.readaloud.app.R.string.abs_waiting_wifi),
        ).assertExists()
        // Wi-Fi returns: the label clears to "Copying to server…".
        FakeHolder.wifiOn.value = true
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithText(
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                    .targetContext.getString(org.readaloud.app.R.string.abs_copying),
            ).fetchSemanticsNodes().isNotEmpty()
        }
        // Wi-Fi drops again: back to "Waiting for Wi-Fi" (M8's live re-check).
        FakeHolder.wifiOn.value = false
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithText(
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                    .targetContext.getString(org.readaloud.app.R.string.abs_waiting_wifi),
            ).fetchSemanticsNodes().isNotEmpty()
        }
    }
}