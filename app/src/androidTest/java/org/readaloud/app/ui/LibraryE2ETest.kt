// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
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
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.DownloadedBook
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.fakeBooks
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.downloads.DownloadsTags
import org.readaloud.app.ui.screens.library.LibraryTags

/**
 * E2E: library tab (Phase 8 redesign).
 * "All" = everything touched (bookmarks + in-progress + downloaded), deduped
 * with badges. "Downloaded" = on-device management (former Downloads screen).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class LibraryE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    private val book1: Book = fakeBooks[0] // LIBRIVOX
    private val book2: Book = fakeBooks[1] // AKNINGA

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun goToLibrary() {
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.awaitTag(LibraryTags.TAB_ALL)
    }

    private fun seedBookmark(book: Book) {
        FakeHolder.bookRepository.bookmarkedBooks.value = listOf(book)
        FakeHolder.bookRepository.bookmarked.add("${book.source.name}:${book.id}")
    }

    private fun seedPosition(book: Book, chapterIndex: Int = 1, progress: Float = 0.4f) {
        val position = PlaybackPosition(
            bookId = book.id,
            bookSource = book.source,
            chapterId = "${book.id}-ch${chapterIndex + 1}",
            positionMs = 60_000,
            updatedAt = System.currentTimeMillis(),
        )
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book,
                position = position,
                chapterIndex = chapterIndex,
                chapterCount = 3,
                progressFraction = progress,
                isFinished = false,
            )
        )
        FakeHolder.playbackRepository.seedPosition(position)
    }

    private fun seedDownload(book: Book, downloaded: Int = 2, total: Int = 3, sizeBytes: Long = 50_000_000) {
        FakeHolder.downloadRepository.downloads.value = listOf(
            DownloadedBook(book, downloaded, total, sizeBytes, isPinned = false)
        )
        FakeHolder.downloadRepository.stats.value =
            org.readaloud.app.domain.model.CacheStats(sizeBytes, 2_000_000_000, 1)
    }

    // --- All tab ---

    @Test
    fun emptyStateWithoutBooks() {
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.EMPTY).assertExists()
    }

    @Test
    fun mergedRowsWithBadges() {
        seedBookmark(book1)
        seedPosition(book2)
        seedDownload(book1)
        goToLibrary()
        // book1: bookmark + downloaded badge; book2: progress
        composeRule.onNodeWithTag("${LibraryTags.ROW}.LIBRIVOX.book1").assertExists()
        composeRule.onNodeWithTag(LibraryTags.DOWNLOAD_BADGE).assertExists()
        composeRule.onNodeWithTag("${LibraryTags.ROW}.AKNINGA.book2").assertExists()
        composeRule.onNodeWithTag(LibraryTags.PROGRESS).assertExists()
        // Chapter label is inside a clickable Row (merged tree absorbs inner tags)
        composeRule.onNodeWithTag(LibraryTags.CHAPTER_LABEL, useUnmergedTree = true).assertExists()
    }

    @Test
    fun removedBookLosesContinueInfoButKeepsMembership() {
        // Continue-listing removal design 4.2: the Library rows merge filters
        // removed books' continue info; membership from a bookmark/download
        // keeps the row listed (design 2.1: it loses the continue sort key
        // and sorts down with the non-continue rows).
        val removedPosition = PlaybackPosition(
            bookId = book1.id,
            bookSource = book1.source,
            chapterId = "${book1.id}-ch2",
            positionMs = 60_000,
            updatedAt = System.currentTimeMillis(),
            removedAt = System.currentTimeMillis(),
        )
        val activePosition = PlaybackPosition(
            bookId = book2.id,
            bookSource = book2.source,
            chapterId = "${book2.id}-ch1",
            positionMs = 30_000,
            updatedAt = System.currentTimeMillis(),
        )
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(book1, removedPosition, 1, 3, 0.4f, isFinished = false),
            ContinueItem(book2, activePosition, 0, 3, 0.2f, isFinished = false),
        )
        FakeHolder.playbackRepository.seedPosition(removedPosition)
        FakeHolder.playbackRepository.seedPosition(activePosition)
        seedBookmark(book1)
        seedDownload(book1)
        goToLibrary()
        // book1's row stays (bookmark + download) without continue info;
        // book2's row keeps its progress - exactly one PROGRESS node.
        composeRule.onNodeWithTag("${LibraryTags.ROW}.LIBRIVOX.book1").assertExists()
        composeRule.onNodeWithTag(LibraryTags.DOWNLOAD_BADGE).assertExists()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(LibraryTags.PROGRESS).fetchSemanticsNodes().size == 1
        }
    }

    @Test
    fun removedBookWithoutMembershipLeavesTheList() {
        // A removed book with neither bookmark nor download leaves the
        // Library list entirely until restored or replayed (design 2.1).
        val removedPosition = PlaybackPosition(
            bookId = book1.id,
            bookSource = book1.source,
            chapterId = "${book1.id}-ch2",
            positionMs = 60_000,
            updatedAt = System.currentTimeMillis(),
            removedAt = System.currentTimeMillis(),
        )
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(book1, removedPosition, 1, 3, 0.4f, isFinished = false),
        )
        FakeHolder.playbackRepository.seedPosition(removedPosition)
        goToLibrary()
        composeRule.onNodeWithTag("${LibraryTags.ROW}.LIBRIVOX.book1").assertDoesNotExist()
        composeRule.onNodeWithTag(LibraryTags.EMPTY).assertExists()
    }

    /** Multi-point horizontal drag: a single moveTo loses gesture tracking. */
    private fun androidx.compose.ui.test.TouchInjectionScope.swipeRowRight() {
        down(center)
        repeat(6) { i ->
            moveTo(center + Offset(x = width.toFloat() * (i + 1) / 8f, y = 0f))
        }
        up()
    }

    @Test
    fun swipeRemovesContinueRowAndUndoRestores() {
        // Design 2.1: right-swipe is the canonical removal gesture; the undo
        // snackbar restores the row with its position intact.
        seedPosition(book1)
        goToLibrary()
        val rowTag = "${LibraryTags.ROW}.LIBRIVOX.book1"
        composeRule.onNodeWithTag(rowTag).assertExists()

        composeRule.onNodeWithTag(rowTag).performTouchInput { swipeRowRight() }
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(rowTag).fetchSemanticsNodes().isEmpty()
        }

        // Undo: the row returns (the continue membership is back).
        composeRule.onNodeWithTag(LibraryTags.SNACKBAR).assertExists()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(rowTag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun longPressRemovesRowInAllTab() {
        // Decision 7: the long-press menu mirrors Home (accessible removal).
        seedPosition(book1)
        goToLibrary()
        val rowTag = "${LibraryTags.ROW}.LIBRIVOX.book1"
        composeRule.onNodeWithTag(rowTag)
            .performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.onNodeWithTag("$rowTag.removeMenu").assertExists()
        composeRule.onNodeWithTag("$rowTag.removeMenu").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(rowTag).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun rowsWithoutActivePositionDoNotReact() {
        // A bookmark-only row has no continue membership to lose: no swipe
        // wrapper, no menu, and the gesture changes nothing.
        seedBookmark(book1)
        goToLibrary()
        val rowTag = "${LibraryTags.ROW}.LIBRIVOX.book1"
        composeRule.onNodeWithTag(rowTag).assertExists()
        composeRule.onNodeWithTag(rowTag).performTouchInput { swipeRowRight() }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(rowTag).assertExists()
        composeRule.onAllNodesWithTag("$rowTag.removeMenu")
            .fetchSemanticsNodes().isEmpty().let {
                check(it) { "a bookmark-only row must not offer removal" }
            }
    }

    @Test
    fun downloadedTabRowStaysAfterRemoval() {
        // Design 2.1/4.2: the Downloaded-tab row keeps its membership (the
        // download remains); only the continue membership goes, and the row
        // stops offering removal once its position is removed.
        seedDownload(book1)
        seedPosition(book1)
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        val rowTag = "${DownloadsTags.ROW}.LIBRIVOX.book1"
        composeRule.onNodeWithTag(rowTag).assertExists()

        composeRule.onNodeWithTag(rowTag)
            .performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.onNodeWithTag("$rowTag.removeMenu").assertExists()
        composeRule.onNodeWithTag("$rowTag.removeMenu").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(rowTag).fetchSemanticsNodes().isNotEmpty()
        }
        // The row stays listed but no longer offers removal.
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(rowTag).assertExists()
        composeRule.onAllNodesWithTag("$rowTag.removeMenu")
            .fetchSemanticsNodes().isEmpty().let {
                check(it) { "a removed+downloaded row must not offer re-removal" }
            }
    }

    @Test
    fun rowTapNavigatesToDetail() {
        seedBookmark(book1)
        goToLibrary()
        composeRule.onNodeWithTag("${LibraryTags.ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE)
    }

    @Test
    fun removeBookmarkFromRow() {
        seedBookmark(book1)
        goToLibrary()
        composeRule.onNodeWithTag("${LibraryTags.REMOVE}.book1").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRIVOX:book1" !in FakeHolder.bookRepository.bookmarked
        }
    }

    // --- Downloaded tab (former Downloads screen) ---

    @Test
    fun downloadedTabShowsManagement() {
        seedDownload(book1)
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.onNodeWithTag(DownloadsTags.STORAGE_LABEL).assertExists()
        composeRule.onNodeWithText("Test Book One").assertExists()
        composeRule.onNodeWithText("2/3 chapters").assertExists()
    }

    @Test
    fun downloadedTabDeleteCallsRepository() {
        seedDownload(book1)
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.onNodeWithTag("${DownloadsTags.DELETE}.book1").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRIVOX:book1" in FakeHolder.downloadRepository.deletedBooks
        }
    }

    @Test
    fun downloadedTabPinToggle() {
        seedDownload(book1)
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.onNodeWithTag("${DownloadsTags.PIN}.book1").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRIVOX:book1" in FakeHolder.downloadRepository.pinnedBooks
        }
    }

    @Test
    fun downloadedTabEmptyState() {
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.onNodeWithTag(DownloadsTags.EMPTY).assertExists()
    }

    // --- F4.3: live download work state on the Downloaded tab ---
    // The row is clickable, so the inner tags live in the unmerged tree.

    @Test
    fun downloadedTabShowsRunningProgressWithCancel() {
        seedDownload(book1)
        FakeHolder.downloadRepository.workStates.value = listOf(
            org.readaloud.app.domain.model.DownloadWorkUi(
                bookId = book1.id, source = book1.source, book = book1,
                progressPercent = 42, failed = false, failedUnitKey = null, failedChain = false,
            ),
        )
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.onNodeWithTag(
            "${DownloadsTags.WORK_STATE}.LIBRIVOX.book1",
            useUnmergedTree = true,
        ).assertExists()
        composeRule.onNodeWithTag("${DownloadsTags.CANCEL}.book1", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            book1.id in FakeHolder.downloadRepository.cancelledBooks
        }
    }

    @Test
    fun downloadedTabShowsFailedWithRetryAndCancel() {
        seedDownload(book1)
        FakeHolder.downloadRepository.workStates.value = listOf(
            org.readaloud.app.domain.model.DownloadWorkUi(
                bookId = book1.id, source = book1.source, book = book1,
                progressPercent = null, failed = true, failedUnitKey = "book1-ch0", failedChain = false,
            ),
        )
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.onNodeWithTag(
            "${DownloadsTags.WORK_STATE}.LIBRIVOX.book1",
            useUnmergedTree = true,
        ).assertExists()
        composeRule.onNodeWithTag("${DownloadsTags.RETRY}.book1", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.downloadRepository.retriedUnits == listOf("LIBRIVOX:book1:book1-ch0") &&
                FakeHolder.downloadRepository.retriedChains == listOf(false)
        }
        composeRule.onNodeWithTag("${DownloadsTags.CANCEL}.book1", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            book1.id in FakeHolder.downloadRepository.cancelledBooks
        }
    }

    @Test
    fun downloadedTabListsABookThatIsOnlyDownloading() {
        // Nothing downloaded yet - the first units are running: the row comes
        // from the work state's book (F4.3), not from the downloads aggregate.
        FakeHolder.downloadRepository.workStates.value = listOf(
            org.readaloud.app.domain.model.DownloadWorkUi(
                bookId = book1.id, source = book1.source, book = book1,
                progressPercent = null, failed = false, failedUnitKey = null, failedChain = false,
            ),
        )
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.onNodeWithTag("${DownloadsTags.ROW}.LIBRIVOX.book1").assertExists()
        composeRule.onNodeWithTag(
            "${DownloadsTags.WORK_STATE}.LIBRIVOX.book1",
            useUnmergedTree = true,
        ).assertExists()
    }
}