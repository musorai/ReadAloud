// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.ExistingWorkPolicy
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import java.io.File

/**
 * The F4.6 start-up reconciler (review remediation plan, decision D2, findings
 * A14/B13): an orphan file is verified against the server's total size through
 * a freshly resolved URL - re-linked on a match, deleted on a definite
 * mismatch, KEPT when verification cannot run (A14); a file with no chapter
 * row goes, a flagged row whose file is missing loses its flags, and a stale
 * kept row (the F2 re-cache marker) re-attaches its file link to the visible
 * row that describes the same chapter. ABS_SERVER files are kept until F4
 * part 2 (TODO in the worker). The fake book repository resolves the fresh
 * URLs; MockWebServer plays the audio server.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class DownloadReconcilerTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @Inject
    lateinit var database: ReadAloudDatabase

    @Inject
    lateinit var reporter: DownloadReconcileReporter

    private lateinit var server: MockWebServer

    private val bookId = "rebook"
    private val source = BookSource.LIBRIVOX

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
        FakeHolder.reset()
        server = MockWebServer()
        server.start()
        // Each test starts with THIS class's own book directories empty
        // (minor 5: no global wipe - other classes' directories stay).
        File(context.filesDir, "downloads/${source.name}/$bookId").deleteRecursively()
        File(context.filesDir, "downloads/ABS_SERVER/absbook").deleteRecursively()
    }

    @After
    fun tearDown() {
        server.shutdown()
        File(context.filesDir, "downloads/${source.name}/$bookId").deleteRecursively()
        File(context.filesDir, "downloads/ABS_SERVER/absbook").deleteRecursively()
    }

    private fun bookDir(sourceName: String = source.name, bookIdValue: String = bookId): File =
        File(File(context.filesDir, "downloads"), "$sourceName/$bookIdValue")

    private fun seedBook(sourceName: String = source.name, bookIdValue: String = bookId) {
        runBlocking {
            database.bookDao().cacheMetadata(
                BookEntity(
                    id = bookIdValue, source = sourceName, title = "Book", author = "Author",
                    genre = null, description = null, coverUrl = null, durationMs = null,
                ),
            )
        }
    }

    private fun chapterRow(
        id: String,
        position: Int,
        audioUrl: String,
        title: String = "Chapter $position",
        stale: Boolean = false,
    ) = ChapterEntity(
        id = id, bookId = bookId, bookSource = source.name, position = position,
        title = title, audioUrl = audioUrl, durationMs = 60_000L, isStale = stale,
    )

    private fun seedChapters(vararg rows: ChapterEntity) {
        runBlocking { database.chapterDao().cacheChapters(bookId, source.name, rows.toList()) }
    }

    /** Marks the rows stale AFTER the re-cache (cacheChapters clears the mark). */
    private fun markStale(ids: List<String>) {
        runBlocking {
            ids.chunked(500).forEach { chunk ->
                database.chapterDao().markStale(bookId, source.name, chunk)
            }
        }
    }

    private fun detailsFor(vararg chapters: org.readaloud.app.domain.model.Chapter) = BookDetails(
        book = Book(id = bookId, source = source, title = "Book", author = "Author"),
        chapters = chapters.toList(),
    )

    private fun freshChapter(id: String, position: Int, url: String, title: String = "Chapter $position") =
        org.readaloud.app.domain.model.Chapter(
            id = id, bookId = bookId, bookSource = source, position = position,
            title = title, audioUrl = url,
        )

    /**
     * Enqueues the reconciler (REPLACE, one-off start-up policy) and waits
     * until its FIRST attempt is done - finished, or retrying (the A14 keep
     * case re-runs with backoff the test does not wait for).
     */
    private fun runReconcilerFirstAttempt(): WorkInfo {
        val request = OneTimeWorkRequestBuilder<DownloadReconcilerWorker>().build()
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(
            DownloadReconcilerWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
        val deadline = android.os.SystemClock.elapsedRealtime() + 20_000
        while (true) {
            val info = workManager.getWorkInfoById(request.id).get()
            if (info != null &&
                (info.state.isFinished || (info.state == WorkInfo.State.ENQUEUED && info.runAttemptCount >= 1))
            ) {
                return info
            }
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("reconciler first attempt did not finish; last ${info?.state}")
            }
            Thread.sleep(20)
        }
    }

    @Test
    fun relinksAnOrphanFileWhenTheFreshSizeMatches() {
        seedBook()
        val freshUrl = server.url("/audio/fresh.mp3").toString()
        seedChapters(chapterRow("c1", 1, "https://stale.example/c1.mp3"))
        val file = File(bookDir(), "c1.mp3")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(10) { 1 })
        // The freshly resolved URL names the SAME total size: re-link.
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-0/10"),
        )
        FakeHolder.bookRepository.detailsToReturn = detailsFor(freshChapter("c1", 1, freshUrl))

        val info = runReconcilerFirstAttempt()
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        runBlocking {
            val row = database.chapterDao().getChapter("c1", bookId, source.name)!!
            assertTrue("the verified file is re-linked", row.isDownloaded)
            assertEquals(file.absolutePath, row.localPath)
        }
        assertTrue("the file stays", file.exists())
    }

    // --- M2: cached details are NOT a fresh resolution ---

    @Test
    fun cachedDetailsNeverVerifyNeverDelete() {
        seedBook()
        seedChapters(chapterRow("c1", 1, "https://stored.example/c1.mp3"))
        val file = File(bookDir(), "c1.mp3")
        file.parentFile!!.mkdirs()
        // The file's size differs from what the server would serve: if the
        // reconciler mistook the router's cached details for a fresh
        // resolution, a mismatch would DELETE a good file (breaks D2).
        file.writeBytes(ByteArray(99) { 1 })
        FakeHolder.bookRepository.detailsToReturn = detailsFor(
            freshChapter("c1", 1, "https://stored.example/c1.mp3"),
        ).copy(fromCache = true)

        val info = runReconcilerFirstAttempt()
        assertEquals("the run is retried for a later verification", WorkInfo.State.ENQUEUED, info.state)
        assertEquals(1, info.runAttemptCount)

        assertTrue("cached details cannot verify: the file is kept (A14)", file.exists())
        runBlocking {
            assertTrue(
                "no re-link on cached details",
                !database.chapterDao().getChapter("c1", bookId, source.name)!!.isDownloaded,
            )
        }
        assertNull(
            "no server request was made against a cached URL",
            server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS),
        )
    }

    // --- minor 1: the snapshot follows the re-links ---

    @Test
    fun legacyCopiesAreReLinkedOnceAndTheDuplicatesGo() {
        seedBook()
        val freshUrl = server.url("/audio/fresh.mp3").toString()
        // C1-era leftovers: TWO rows share one audio URL and each downloaded
        // its own full copy of the same file.
        seedChapters(
            chapterRow("c1", 1, "https://stored.example/c1.mp3"),
            chapterRow("c2", 2, "https://stored.example/c1.mp3"),
        )
        val first = File(bookDir(), "c1.mp3")
        val second = File(bookDir(), "c2.mp3")
        first.parentFile!!.mkdirs()
        first.writeBytes(ByteArray(10) { 1 })
        second.writeBytes(ByteArray(10) { 1 })
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-0/10"),
        )
        FakeHolder.bookRepository.detailsToReturn = detailsFor(freshChapter("c1", 1, freshUrl))

        val info = runReconcilerFirstAttempt()
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        runBlocking {
            listOf("c1", "c2").forEach { id ->
                val row = database.chapterDao().getChapter(id, bookId, source.name)!!
                assertTrue("$id is re-linked", row.isDownloaded)
                assertEquals("both rows share the first verified file", first.absolutePath, row.localPath)
            }
        }
        assertTrue("the verified file stays", first.exists())
        assertFalse(
            "the second copy is an unreferenced duplicate once the snapshot followed the re-link",
            second.exists(),
        )
        assertNotNull("exactly one verification happened", server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS))
        assertNull("no second verification: the duplicate needed none", server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS))
    }

    // --- minor 4: a stale unflagged row's file is a no-row file ---

    @Test
    fun aFileOfAStaleUnflaggedRowIsDeletedNotKeptForever() {
        seedBook()
        // The listing renamed the chapter AND changed its title: the stale
        // row old1 matches nothing (no re-attach) and stays unflagged - the
        // file can never be owned again.
        seedChapters(
            chapterRow("new1", 1, "https://stored.example/new1.mp3", title = "Renamed Chapter"),
            chapterRow("old1", 1, "https://stored.example/old1.mp3", title = "Chapter One", stale = true),
        )
        markStale(listOf("old1"))
        val file = File(bookDir(), "old1.mp3")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(12) { 1 })

        val info = runReconcilerFirstAttempt()
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        assertFalse("a file nothing can ever reference goes", file.exists())
        assertEquals(12L, reporter.freedBytes.value)
    }

    @Test
    fun deletesAnOrphanFileOnADefiniteMismatch() {
        seedBook()
        val freshUrl = server.url("/audio/fresh.mp3").toString()
        seedChapters(chapterRow("c1", 1, "https://stale.example/c1.mp3"))
        val file = File(bookDir(), "c1.mp3")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(99) { 1 })
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-0/10"),
        )
        FakeHolder.bookRepository.detailsToReturn = detailsFor(freshChapter("c1", 1, freshUrl))

        val info = runReconcilerFirstAttempt()
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        assertFalse("a definite mismatch deletes the file", file.exists())
        assertEquals("the freed space is reported once (F4.6)", 99L, reporter.freedBytes.value)
        runBlocking {
            assertTrue(
                "the row keeps no flags",
                !database.chapterDao().getChapter("c1", bookId, source.name)!!.isDownloaded,
            )
        }
    }

    @Test
    fun keepsTheFileWhenVerificationCannotRun() {
        seedBook()
        val freshUrl = server.url("/audio/fresh.mp3").toString()
        seedChapters(chapterRow("c1", 1, "https://stale.example/c1.mp3"))
        val file = File(bookDir(), "c1.mp3")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(10) { 1 })
        // The fresh URL answers with a captive portal: no total size, the
        // verification cannot run.
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html>captive portal</html>"),
        )
        FakeHolder.bookRepository.detailsToReturn = detailsFor(freshChapter("c1", 1, freshUrl))

        val info = runReconcilerFirstAttempt()
        assertEquals("the run is retried for a later verification", WorkInfo.State.ENQUEUED, info.state)
        assertEquals(1, info.runAttemptCount)

        assertTrue("verification could not run: the file is kept (A14)", file.exists())
        runBlocking {
            assertTrue(
                "no re-link happened without verification",
                !database.chapterDao().getChapter("c1", bookId, source.name)!!.isDownloaded,
            )
        }
    }

    @Test
    fun deletesAFileWithNoChapterRowAtAll() {
        seedBook()
        seedChapters(chapterRow("c1", 1, "https://stored.example/c1.mp3"))
        val ghost = File(bookDir(), "ghost.mp3")
        ghost.parentFile!!.mkdirs()
        ghost.writeBytes(ByteArray(8) { 2 })

        val info = runReconcilerFirstAttempt()
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        assertFalse("a file nothing can reference goes", ghost.exists())
        runBlocking {
            assertTrue(
                "the listed chapter is untouched",
                database.chapterDao().getChapter("c1", bookId, source.name)!!.id == "c1",
            )
        }
    }

    @Test
    fun clearsFlagsForAFlaggedRowWhoseFileIsMissing() = runBlocking {
        seedBook()
        seedChapters(chapterRow("c1", 1, "https://stored.example/c1.mp3"))
        // Flagged, but the file is gone (backup restore that excluded downloads).
        database.chapterDao().updateDownloadStatus("c1", bookId, source.name, true, "/nonexistent/path/c1.mp3", 555L)

        val info = runReconcilerFirstAttempt()
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        val row = database.chapterDao().getChapter("c1", bookId, source.name)!!
        assertTrue("the flags are cleared, the row stays (F9.1)", !row.isDownloaded && row.localPath == null)
    }

    @Test
    fun reattachesAStaleRowLinkToTheVisibleRowOfTheSameChapter() = runBlocking {
        seedBook()
        // The re-scan renamed the id (IA file name, ABS ino): the downloaded
        // row old1 is hidden as stale, the listing's new1 is visible and
        // unflagged - same position, same title.
        seedChapters(
            chapterRow("new1", 1, "https://stored.example/new1.mp3", title = "Chapter One"),
            chapterRow("old1", 1, "https://stored.example/old1.mp3", title = "Chapter One", stale = true),
        )
        markStale(listOf("old1"))
        val file = File(bookDir(), "old1.mp3")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(12) { 1 })
        database.chapterDao().updateDownloadStatus("old1", bookId, source.name, true, file.absolutePath, 888L)

        val info = runReconcilerFirstAttempt()
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        val visible = database.chapterDao().getChapter("new1", bookId, source.name)!!
        assertTrue("the visible row now carries the download", visible.isDownloaded)
        assertEquals("the file link moved", file.absolutePath, visible.localPath)
        assertEquals("the original download date is preserved", 888L, visible.downloadedAt)
        val stale = database.chapterDao().getChapter("old1", bookId, source.name)!!
        assertTrue("the stale row released the link", !stale.isDownloaded && stale.localPath == null)
        assertTrue("the file stays reachable through the visible row", file.exists())
    }

    @Test
    fun keepsAbsServerFilesUntilPartTwo() {
        val absSource = BookSource.ABS_SERVER.name
        seedBook(sourceName = absSource, bookIdValue = "absbook")
        runBlocking {
            database.chapterDao().cacheChapters(
                "absbook", absSource,
                listOf(
                    ChapterEntity(
                        id = "abs-1", bookId = "absbook", bookSource = absSource, position = 1,
                        title = "Track 1", audioUrl = "https://abs.example/1.mp3", durationMs = 60_000L,
                    ),
                ),
            )
        }
        val orphan = File(bookDir(absSource, "absbook"), "abs-orphan.mp3")
        orphan.parentFile!!.mkdirs()
        orphan.writeBytes(ByteArray(9) { 3 })

        val info = runReconcilerFirstAttempt()
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        assertTrue(
            "TODO(F4 part 2): ABS_SERVER orphan files are kept, never verified or deleted",
            orphan.exists(),
        )
    }
}
