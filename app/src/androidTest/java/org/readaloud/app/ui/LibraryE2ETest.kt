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
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.DownloadedBook
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.testing.FakeHolder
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
    val notificationPermission = androidx.test.rule.GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS
    )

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
}