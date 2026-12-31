// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @javax.inject.Inject
    lateinit var copyBackoff: org.readaloud.app.data.download.CopyBackoff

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
        hiltRule.inject()
        FakeHolder.reset()
        // Injectable backoff: the bounded scan poll runs with test-sized
        // delays (no real-time waits).
        copyBackoff.scanAttempts = 3
        copyBackoff.scanBaseMs = 1L
        copyBackoff.chaptersAttempts = 3
        copyBackoff.chaptersBaseMs = 1L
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
            val currentSettings = FakeHolder.settingsRepository.state.value
            org.readaloud.app.data.download.AbsCopyWorker.enqueue(
                context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext,
                bookKey = "LIBRIVOX:book2",
                bookId = "book2",
                source = "LIBRIVOX",
                title = "Second Book",
                author = "",
                keepLocal = false,
                wifiOnly = true,
                destination = org.readaloud.app.data.download.AbsCopyDestination(
                    serverUrl = currentSettings.absUrl,
                    libraryId = currentSettings.absLibraryId,
                    folderId = currentSettings.absFolderId,
                ),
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
    /**
     * Blocker 1 (the re-check round): Retry goes through the REAL retryCopy,
     * whose markCopyingUnlessSent must keep a FAILED_PENDING_SCAN row's
     * marker - the enqueued attempt is poll-only: only lookups reach the
     * server, NO upload, and the marker is never reset.
     */
    @Test
    fun retryOfAPendingScanRowRunsPollOnlyWithNoUpload() {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        var searchRequests = 0
        var uploadRequests = 0
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse = when {
                request.path!!.contains("/search?q=") -> {
                    searchRequests++
                    okhttp3.mockwebserver.MockResponse().setResponseCode(200)
                        .setBody(searchJson(if (searchRequests < 2) null else "scanned-item"))
                }
                request.path!!.startsWith("/api/upload") -> {
                    uploadRequests++
                    okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody("OK")
                }
                else -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
            }
        }
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        kotlinx.coroutines.runBlocking {
            FakeHolder.database.bookDao().cacheMetadata(
                org.readaloud.app.data.local.db.entity.BookEntity(
                    id = "book2", source = "LIBRIVOX", title = "Second Book", author = "",
                    genre = null, description = null, coverUrl = null, durationMs = null,
                ),
            )
            FakeHolder.database.chapterDao().cacheChapters(
                "book2", "LIBRIVOX",
                listOf(
                    org.readaloud.app.data.local.db.entity.ChapterEntity(
                        id = "b2c0", bookId = "book2", bookSource = "LIBRIVOX", position = 1,
                        title = "Chapter One", audioUrl = server.url("/audio/b2c0.mp3").toString(),
                        durationMs = 60_000L,
                    ),
                ),
            )
            FakeHolder.serverCopyRepository.upsert(
                ServerCopy(
                    bookKey = "LIBRIVOX:book2",
                    status = CopyStatus.FAILED_PENDING_SCAN,
                    bookId = "book2",
                    source = "LIBRIVOX",
                    title = "Second Book",
                ),
            )
            FakeHolder.settingsRepository.state.value =
                FakeHolder.settingsRepository.state.value.copy(
                    absUrl = server.url("/").toString(),
                    absLibraryId = "lib1",
                    absFolderId = "folder1",
                    absWifiOnly = false,
                )
            FakeHolder.settingsDataStore.updateData {
                it.toMutablePreferences().apply {
                    this[androidx.datastore.preferences.core.stringPreferencesKey("abs_url")] =
                        server.url("/").toString()
                }
            }
        }
        try {
            composeRule.onNodeWithTag("nav.library").performClick()
            composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
            composeRule.waitUntil(timeoutMillis = 3000) {
                composeRule.onAllNodesWithTag("library.copyJob.LIBRIVOX:book2")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("library.copyJobRetry.LIBRIVOX:book2").performClick()

            // The poll-only attempt: it ends COPIED when the scan surfaces
            // the item (the upload count stays at zero the whole time).
            val workManager = androidx.work.WorkManager.getInstance(context)
            val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
            var copied = false
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                val driver = androidx.work.testing.WorkManagerTestInitHelper.getTestDriver(context)
                workManager.getWorkInfosByTag(
                    org.readaloud.app.data.download.AbsCopyWorker.COPY_BOOK_TAG_PREFIX + "LIBRIVOX:book2",
                ).get()
                    .filter { !it.state.isFinished }
                    .forEach { driver?.setAllConstraintsMet(it.id) }
                if (FakeHolder.serverCopyRepository.copies.value.firstOrNull()?.status == CopyStatus.COPIED) {
                    copied = true
                    break
                }
                Thread.sleep(20)
            }
            assertTrue("the poll-only retry surfaced the item", copied)
            assertTrue("only lookups reached the server", searchRequests >= 2)
            assertEquals("NO upload reached the server", 0, uploadRequests)
            assertEquals(
                "scanned-item",
                FakeHolder.serverCopyRepository.copies.value.single().itemId,
            )
        } finally {
            server.shutdown()
        }
    }

    /**
     * Blocker 2 (the re-check round): a CANCEL of an UPLOAD_SENT job must not
     * delete the marker row (the deleted marker invited a duplicate upload);
     * it ends FAILED_PENDING_SCAN. A COPYING job's cancel still deletes the
     * row (the existing copyQueueListsJobsAndCancelRemovesRow covers that).
     */
    @Test
    fun cancelOfAnUploadSentJobKeepsTheMarkerRow() {
        kotlinx.coroutines.runBlocking {
            FakeHolder.serverCopyRepository.upsert(
                ServerCopy(
                    bookKey = "LIBRIVOX:book2",
                    status = CopyStatus.UPLOAD_SENT,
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
            FakeHolder.serverCopyRepository.copies.value.firstOrNull()?.status == CopyStatus.FAILED_PENDING_SCAN
        }
        assertEquals(
            "the cancelled marker row ends FAILED_PENDING_SCAN, NOT deleted",
            1,
            FakeHolder.serverCopyRepository.copies.value.size,
        )
    }

    /** The search answer for the copy's lookup: one matching item, or none. */
    private fun searchJson(itemId: String?): String {
        val parts = buildList {
            itemId?.let {
                add("""{"libraryItem":{"id":"$it","media":{"metadata":{"title":"Second Book","authorName":""}}}}""")
            }
        }
        return """{"book":[${parts.joinToString(",")}]}"""
    }
}
