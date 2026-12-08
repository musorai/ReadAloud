package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
}