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
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.DownloadedBook
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.fakeBooks
import org.readaloud.app.ui.screens.downloads.DownloadsTags

/**
 * E2E: downloads screen (plan Phase 7, downloads rows).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DownloadsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun goToDownloads() {
        composeRule.onNodeWithTag("nav.downloads").performClick()
    }

    private fun seedDownload(downloaded: Int = 2, total: Int = 3, sizeBytes: Long = 50_000_000) {
        FakeHolder.downloadRepository.downloads.value = listOf(
            DownloadedBook(
                book = fakeBooks[0],
                downloadedChapters = downloaded,
                totalChapters = total,
                sizeBytes = sizeBytes,
                isPinned = false,
            )
        )
        FakeHolder.downloadRepository.stats.value =
            org.readaloud.app.domain.model.CacheStats(sizeBytes, 2_000_000_000, 1)
    }

    @Test
    fun emptyStateWithoutDownloads() {
        goToDownloads()
        composeRule.onNodeWithTag(DownloadsTags.EMPTY).assertExists()
    }

    @Test
    fun downloadedBookWithProgressShown() {
        seedDownload()
        goToDownloads()
        composeRule.onNodeWithText("Test Book One").assertExists()
        composeRule.onNodeWithText("2/3 chapters").assertExists()
    }

    @Test
    fun deleteCallsRepository() {
        seedDownload()
        goToDownloads()
        composeRule.onNodeWithTag("${DownloadsTags.DELETE}.book1").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRIVOX:book1" in FakeHolder.downloadRepository.deletedBooks
        }
    }

    @Test
    fun pinToggleCallsRepository() {
        seedDownload()
        goToDownloads()
        composeRule.onNodeWithTag("${DownloadsTags.PIN}.book1").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRIVOX:book1" in FakeHolder.downloadRepository.pinnedBooks
        }
    }

    @Test
    fun storageUsageLabelShown() {
        seedDownload(sizeBytes = 1_500_000_000)
        goToDownloads()
        composeRule.onNodeWithTag(DownloadsTags.STORAGE_LABEL).assertExists()
    }
}