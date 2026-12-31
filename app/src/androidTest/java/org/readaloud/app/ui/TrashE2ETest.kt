// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.fakeBooks
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.library.LibraryTags
import org.readaloud.app.ui.screens.trash.TrashTags

/**
 * E2E: the trash (continue-listing removal design 2.2/4.3). Entry count,
 * identity listing, restore semantics (the finished rule takes precedence),
 * permanent deletion, the session-holds block (holder-injection route, R1)
 * and the play-from-detail restore path.
 *
 * Tag lookup note: the badge/source/meta tags sit on plain Text nodes inside
 * clickable rows/buttons, which the merged tree absorbs into the interactive
 * ancestor (the chapter-label precedent in LibraryE2ETest) - those assertions
 * use the unmerged tree; interactive tags (rows, icon buttons) resolve in the
 * merged tree.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class TrashE2ETest {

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

    /** Seeds one continue item + position; APPENDS so multi-book seeds stack. */
    private fun seedContinue(book: Book, finished: Boolean = false) {
        val position = PlaybackPosition(
            bookId = book.id,
            bookSource = book.source,
            chapterId = "${book.id}-ch2",
            positionMs = 45_000,
            updatedAt = System.currentTimeMillis(),
        )
        FakeHolder.playbackRepository.continueItems.value =
            FakeHolder.playbackRepository.continueItems.value + ContinueItem(
                book = book,
                position = position,
                chapterIndex = 1,
                chapterCount = 3,
                progressFraction = if (finished) 1f else 0.5f,
                isFinished = finished,
            )
        FakeHolder.playbackRepository.seedPosition(position)
    }

    private fun remove(book: Book) = runBlocking {
        FakeHolder.playbackRepository.removeFromContinue(book.id, book.source)
    }

    private fun goToLibrary() {
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.awaitTag(LibraryTags.TAB_ALL)
    }

    private fun openTrash() {
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TRASH).performClick()
        composeRule.awaitTag(TrashTags.COUNT)
    }

    /** Direct text read of an unmerged node (the text assertions re-fetch
     *  against the merged tree, which absorbs plain-Text tags). */
    private fun nodeText(tag: String): String {
        val node = composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        return node.config[androidx.compose.ui.semantics.SemanticsProperties.Text]
            ?.joinToString("") { it.text }
            .orEmpty()
    }

    @Test
    fun trashEntryHiddenAtZeroAndCountsRemovals() {
        // Design 2.2 / plan review finding 16: the badge is hidden at zero.
        seedContinue(book1)
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TRASH).assertExists()
        composeRule.onAllNodesWithTag(LibraryTags.TRASH_BADGE).fetchSemanticsNodes().isEmpty()
            .let { check(it) { "the badge must be hidden at zero" } }

        remove(book1)
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(LibraryTags.TRASH_BADGE, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(LibraryTags.TRASH_BADGE, useUnmergedTree = true)
            .assertTextEquals("1")

        // Restoring brings the count back to zero (badge hidden again).
        openTrash()
        composeRule.onNodeWithTag("${TrashTags.ROW}.LIBRIVOX.book1.${TrashTags.RESTORE}").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(TrashTags.ROW).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(LibraryTags.TAB_ALL)
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(LibraryTags.TRASH_BADGE, useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun trashListsRemovedBooksWithIdentity() {
        // Design 2.2: title, author, source/recording identity, live progress
        // and removal time - positions are per recording.
        seedContinue(book1)
        remove(book1)
        openTrash()
        val rowTag = "${TrashTags.ROW}.LIBRIVOX.book1"
        composeRule.onNodeWithTag(rowTag).assertExists()
        val sourceText = nodeText("$rowTag.${TrashTags.SOURCE}")
        check(sourceText == "LibriVox") { "source identity was '$sourceText'" }
        val metaText = nodeText("$rowTag.${TrashTags.META}")
        check(metaText.contains("Removed")) { "removal time was missing: '$metaText'" }
        check(metaText.contains("50%")) { "live progress was missing: '$metaText'" }
    }

    @Test
    fun restoreReturnsUnfinishedBookToLaneAndLibrary() {
        seedContinue(book1)
        remove(book1)
        openTrash()
        composeRule.onNodeWithTag("${TrashTags.ROW}.LIBRIVOX.book1.${TrashTags.RESTORE}").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(TrashTags.ROW).fetchSemanticsNodes().isEmpty()
        }
        // The Library row is back...
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(LibraryTags.TAB_ALL)
        composeRule.onNodeWithTag("${LibraryTags.ROW}.LIBRIVOX.book1").assertExists()
        // ...and so is the Home continue lane.
        composeRule.onNodeWithTag("nav.home").performClick()
        composeRule.awaitTag("home.shelfSection.CONTINUE_LISTENING")
    }

    @Test
    fun restoreFinishedBookReturnsToLibraryOnly() {
        // Plan review finding 5: the existing finished rule takes precedence -
        // a restored FINISHED book returns to the Library but NOT to the Home
        // lane (finished recordings leave the lane).
        seedContinue(book1, finished = true)
        remove(book1)
        openTrash()
        composeRule.onNodeWithTag("${TrashTags.ROW}.LIBRIVOX.book1.${TrashTags.RESTORE}").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(TrashTags.ROW).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(LibraryTags.TAB_ALL)
        composeRule.onNodeWithTag("${LibraryTags.ROW}.LIBRIVOX.book1").assertExists()
        composeRule.onNodeWithTag("nav.home").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            runCatching {
                composeRule.onNodeWithTag("home.shelves").performScrollToKey("DISCOVERY_PROFILE:default-balanced")
            }.isSuccess
        }
        composeRule.awaitTag("home.shelfSection.DISCOVERY_PROFILE.default-balanced")
        val index = composeRule.onNodeWithTag("home.shelves").fetchSemanticsNode()
            .config[SemanticsProperties.IndexForKey]
        check(index("CONTINUE_LISTENING") < 0) { "a finished book must not return to the continue lane" }
    }

    @Test
    fun permanentDeleteErasesTheBook() {
        // Design 4.3: after permanent deletion the book behaves like a
        // never-played book - no row anywhere, no position.
        seedContinue(book1)
        remove(book1)
        openTrash()
        val rowTag = "${TrashTags.ROW}.LIBRIVOX.book1"
        composeRule.onNodeWithTag("$rowTag.${TrashTags.DELETE}").performClick()
        // Irreversibility confirmation, then the delete.
        composeRule.onNodeWithTag(TrashTags.DELETE_CONFIRM).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(rowTag).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(LibraryTags.TAB_ALL)
        composeRule.onAllNodesWithTag("${LibraryTags.ROW}.LIBRIVOX.book1")
            .fetchSemanticsNodes().isEmpty().let {
                check(it) { "a permanently deleted book leaves the Library" }
            }
        runBlocking {
            check(FakeHolder.playbackRepository.getPosition(book1.id, book1.source) == null) {
                "the position row must be erased"
            }
        }
    }

    @Test
    fun sessionHeldBookIsBlockedAndEmptyTrashKeepsIt() {
        // Decision 6 / design 4.3: the loaded session's book (playing, paused
        // or ended) cannot be permanently deleted; empty trash deletes the
        // rest and reports what was kept. Holder-injection route (R1): the
        // service is never started.
        seedContinue(book1)
        seedContinue(book2)
        remove(book1)
        remove(book2)
        FakeHolder.playbackSessionHolder.set("book1", BookSource.LIBRIVOX)
        openTrash()

        // Per-book permanent delete of the session's book: blocked.
        composeRule.onNodeWithTag("${TrashTags.ROW}.LIBRIVOX.book1.${TrashTags.DELETE}").performClick()
        composeRule.onNodeWithTag(TrashTags.DELETE_CONFIRM).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithText("Still loaded in the player")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${TrashTags.ROW}.LIBRIVOX.book1").assertExists()

        // Empty trash: the dialog states the count AND the kept book.
        println("DIAG holder=" + FakeHolder.playbackSessionHolder.current.value)
        composeRule.onNodeWithTag(TrashTags.EMPTY_TRASH).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithText(
                "still loaded in the player", substring = true,
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(TrashTags.EMPTY_CONFIRM).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${TrashTags.ROW}.AKNINGA.book2")
                .fetchSemanticsNodes().isEmpty()
        }
        // The session's book stays listed, and the kept-report arrives.
        composeRule.onNodeWithTag("${TrashTags.ROW}.LIBRIVOX.book1").assertExists()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithText(
                "The book still loaded in the player is kept.",
            ).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun trashRowOpensDetailAndPlayingRestores() {
        // Design 2.2: the trash is the only surface for a removed book with no
        // bookmark/download; playing from the detail restores it (R1).
        seedContinue(book1)
        remove(book1)
        openTrash()
        composeRule.onNodeWithTag("${TrashTags.ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE, timeoutMs = 10_000)
        composeRule.onNodeWithTag(BookDetailTags.PLAY).performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runBlocking {
                FakeHolder.playbackRepository.getPosition(book1.id, book1.source)?.removedAt
            } == null
        }
    }
}