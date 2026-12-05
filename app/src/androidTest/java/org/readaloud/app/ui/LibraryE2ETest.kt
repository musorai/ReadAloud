package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.fakeBooks
import org.readaloud.app.ui.screens.library.LibraryTags

/**
 * E2E: library screen (plan Phase 7, library rows).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class LibraryE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun goToLibrary() {
        composeRule.onNodeWithTag("nav.library").performClick()
    }

    private fun seedBookmarks(vararg books: Book) {
        FakeHolder.bookRepository.bookmarkedBooks.value = books.toList()
        books.forEach { FakeHolder.bookRepository.bookmarked.add("${it.source.name}:${it.id}") }
    }

    @Test
    fun emptyStateShownWithoutBookmarks() {
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.EMPTY).assertExists()
    }

    @Test
    fun bookmarkedBooksListed() {
        seedBookmarks(fakeBooks[0])
        goToLibrary()
        composeRule.awaitTag("${LibraryTags.ROW}.LIBRIVOX.book1")
        composeRule.onNodeWithText("Test Book One").assertExists()
    }

    @Test
    fun removeBookmarkWithUndo() {
        seedBookmarks(fakeBooks[0])
        goToLibrary()
        composeRule.onNodeWithTag("${LibraryTags.REMOVE}.book1").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRIVOX:book1" !in FakeHolder.bookRepository.bookmarked
        }
    }

    @Test
    fun downloadedFilterTab() {
        seedBookmarks(fakeBooks[0])
        goToLibrary()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        // book1 is not downloaded in the fake -> empty list under Downloaded filter
        composeRule.onNodeWithTag(LibraryTags.EMPTY).assertExists()
        composeRule.onNodeWithTag(LibraryTags.TAB_ALL).performClick()
        composeRule.onNodeWithText("Test Book One").assertExists()
    }

    @Test
    fun rowTapNavigatesToDetail() {
        seedBookmarks(fakeBooks[0])
        goToLibrary()
        composeRule.onNodeWithTag("${LibraryTags.ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE)
    }
}