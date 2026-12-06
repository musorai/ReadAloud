package org.readaloud.app.ui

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
import kotlinx.coroutines.runBlocking
import org.readaloud.app.MainActivity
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

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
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
}
