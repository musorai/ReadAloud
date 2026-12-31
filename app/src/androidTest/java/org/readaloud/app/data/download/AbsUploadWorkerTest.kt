// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import android.content.Context
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartReader
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.domain.model.ServerCopy
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import java.io.File

/**
 * The F4.8 copy-worker contract (review remediation plan, finding H12, plus
 * the re-check round's safety rule: the app NEVER uploads unless a SUCCESSFUL
 * lookup said NotFound and no earlier upload of this book may be in flight or
 * pending a scan). Covered here: the MANDATORY pre-upload lookup (Found
 * copies with that itemId and NO upload, Inconclusive refuses, NotFound is
 * the only upload path, and a lookup that THROWS never uploads - B1), the
 * UPLOAD_SENT marker (written before the request; every ambiguity - a 200
 * scan poll, a 409/500, an IOException - polls the lookup and NEVER uploads
 * again; the bounded poll ends FAILED_PENDING_SCAN, whose user Retry polls
 * only), the status mapping (400/403/404; 401 after the one re-login), the
 * akniga single upload + the D3 chapters post (500-until-scan backoff; a
 * plain lookup Found on an existing item posts NOTHING - B2), staging
 * survival across retries and its terminal deletion, the visible-listing
 * upload rule, the ForegroundInfo, and the UNMETERED/CONNECTED constraint.
 * MockWebServer plays the ABS server; the F0.3 WorkManager test rule drives
 * the real worker through Hilt with the graph's AbsClient (base URL = the
 * seeded `abs_url` of the pinned settings DataStore).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class AbsUploadWorkerTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @Inject
    lateinit var database: ReadAloudDatabase

    @Inject
    lateinit var secretStore: SecureSecretStore

    @Inject
    lateinit var copyBackoff: CopyBackoff

    private lateinit var server: MockWebServer
    private lateinit var workManager: WorkManager

    private val bookId = "cbook"
    private val source = BookSource.LIBRIVOX.name
    private val libraryId = "lib1"
    private val copyKey = "$source:$bookId"

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun bookDir(): File = File(File(context.filesDir, "downloads/$source"), bookId)
    private fun stagingDir(): File = File(context.filesDir, "copy-staging/$copyKey")

    private val title = "Copy Book"
    private val author = "Copy Author"

    /** Upload bodies captured by the scan-poll test's dispatcher. */
    private val dispatcherUploadBodies = mutableListOf<String>()

    private fun okioBuffer(bytes: ByteArray) = okio.Buffer().write(bytes)

    /**
     * The upload oracle, shared by the worker test and the boundary/spoof
     * regressions: parses the body with the REAL boundary from its own
     * Content-Type header (OkHttp's [MultipartReader]) and requires exactly
     * one file part whose filename is [expectedFilename] and whose payload
     * is byte-for-byte [expectedBytes]. The random boundary - a UUID whose
     * hex can carry any pair, the `c9` inside `d7809c93…` that tripped the
     * old whole-body `contains("c9")` twice on full-suite runs - and every
     * text part are invisible to the verdict, and a spoofed text part or a
     * wrong actual file part fails with its evidence.
     */
    private fun assertSoleFilePart(
        body: ByteArray,
        contentType: String,
        expectedFilename: String,
        expectedBytes: ByteArray,
    ) {
        val boundary = contentType.toMediaTypeOrNull()?.parameter("boundary")
        assertNotNull(
            "the upload Content-Type must carry a multipart boundary: $contentType",
            boundary,
        )
        val fileParts = mutableListOf<Pair<String, ByteArray>>()
        MultipartReader(Buffer().apply { write(body) }, boundary!!).use { reader ->
            while (true) {
                val part = reader.nextPart() ?: break
                part.use {
                    val filename = Regex("filename=\"([^\"]*)\"")
                        .find(it.headers["Content-Disposition"].orEmpty())
                        ?.groupValues?.get(1)
                    if (filename != null) {
                        fileParts.add(filename to it.body.readByteArray())
                    }
                }
            }
        }
        assertEquals(
            "exactly one file part uploads - fileParts=${fileParts.map { (name, bytes) -> "$name ${bytes.size}B" }}",
            1,
            fileParts.size,
        )
        assertEquals(
            "the file part's name - fileParts=${fileParts.map { (name, bytes) -> "$name ${bytes.size}B" }}",
            expectedFilename,
            fileParts.single().first,
        )
        assertTrue(
            "the file part's payload is byte-for-byte the expected one - " +
                "got ${fileParts.single().second.size}B/${fileParts.single().second.take(4).joinToString()} " +
                "expected ${expectedBytes.size}B/${expectedBytes.take(4).joinToString()}",
            fileParts.single().second.contentEquals(expectedBytes),
        )
    }

    @Before
    fun setUp() {
        hiltRule.inject()
        FakeHolder.reset()
        // Injectable backoff: the bounded scan/chapters loops run with
        // test-sized delays (no real-time waits).
        copyBackoff.scanAttempts = 3
        copyBackoff.scanBaseMs = 1L
        copyBackoff.chaptersAttempts = 3
        copyBackoff.chaptersBaseMs = 1L
        server = MockWebServer()
        server.start()
        workManager = WorkManager.getInstance(ApplicationProvider.getApplicationContext())
        File(context.filesDir, "downloads/$source/$bookId").deleteRecursively()
        stagingDir().deleteRecursively()
        runBlocking {
            database.bookDao().cacheMetadata(
                BookEntity(
                    id = bookId, source = source, title = title, author = author,
                    genre = null, description = null, coverUrl = null, durationMs = null,
                ),
            )
            FakeHolder.settingsRepository.state.value = AppSettings(
                absUrl = server.url("/").toString(),
                absLibraryId = libraryId,
                absFolderId = "folder1",
                absWifiOnly = false,
            )
            // The graph's AbsClient reads its base from the pinned settings
            // DataStore (the key names are the stored format).
            FakeHolder.settingsDataStore.updateData {
                it.toMutablePreferences().apply {
                    this[stringPreferencesKey("abs_url")] = server.url("/").toString()
                }
            }
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
        File(context.filesDir, "downloads/$source/$bookId").deleteRecursively()
        stagingDir().deleteRecursively()
    }

    private fun seedDownloadedChapter(id: String, position: Int, bytes: Int = 32): File {
        val file = File(bookDir(), "$id.mp3")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(bytes) { 1 })
        runBlocking {
            database.chapterDao().cacheChapters(
                bookId, source,
                listOf(
                    ChapterEntity(
                        id = id, bookId = bookId, bookSource = source, position = position,
                        title = "Chapter $position", audioUrl = server.url("/audio/$id.mp3").toString(),
                        durationMs = 60_000L,
                    ),
                ),
            )
            database.chapterDao().updateDownloadStatus(id, bookId, source, true, file.absolutePath, 100L)
        }
        return file
    }

    private fun seedRemoteChapter(id: String, position: Int) {
        runBlocking {
            database.chapterDao().cacheChapters(
                bookId, source,
                listOf(
                    ChapterEntity(
                        id = id, bookId = bookId, bookSource = source, position = position,
                        title = "Chapter $position", audioUrl = server.url("/audio/$id.mp3").toString(),
                        durationMs = 60_000L,
                    ),
                ),
            )
        }
    }

    private fun copyDestination() = AbsCopyDestination(
        serverUrl = server.url("/").toString(),
        libraryId = libraryId,
        folderId = "folder1",
    )

    private fun enqueueCopy() {
        AbsCopyWorker.enqueue(
            context = context,
            bookKey = copyKey,
            bookId = bookId,
            source = source,
            title = title,
            author = author,
            keepLocal = false,
            wifiOnly = false,
            destination = copyDestination(),
        )
    }

    /** Non-finished OR finished work infos for this book's copy tag (plus legacy unique name). */
    private fun copyWorkInfos(bookKey: String): List<WorkInfo> =
        (workManager.getWorkInfosByTag(AbsCopyWorker.COPY_BOOK_TAG_PREFIX + bookKey).get() +
            workManager.getWorkInfosForUniqueWork(AbsCopyWorker.legacyWorkName(bookKey)).get())
            .distinctBy { it.id }

    /** Satisfies the CONNECTED constraint (M19) for the book copy's pending work. */
    private fun meetCopyConstraints(bookKey: String) {
        val driver = WorkManagerTestInitHelper.getTestDriver(context) ?: return
        copyWorkInfos(bookKey)
            .filter { !it.state.isFinished }
            .forEach { driver.setAllConstraintsMet(it.id) }
    }

    /** Polls the copy's work until it is finished and returns the state. */
    private fun awaitCopyFinished(bookKey: String = copyKey): WorkInfo.State {
        val deadline = android.os.SystemClock.elapsedRealtime() + 60_000
        while (true) {
            val info = copyWorkInfos(bookKey).firstOrNull()
            if (info != null) meetCopyConstraints(bookKey)
            if (info != null && info.state.isFinished) return info.state
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("the copy never finished; last ${info?.state}")
            }
            android.os.SystemClock.sleep(20)
        }
    }

    /** The search answer for the pre-upload lookup: one matching item, or none. */
    private fun searchJson(itemId: String?, hits: Int = 0): String {
        val parts = buildList {
            itemId?.let {
                add("""{"libraryItem":{"id":"$it","media":{"metadata":{"title":"$title","authorName":"$author"}}}}""")
            }
            repeat(hits) { index ->
                add("""{"libraryItem":{"id":"other$index","media":{"metadata":{"title":"Other $index","authorName":"Other Author"}}}}""")
            }
        }
        return """{"book":[${parts.joinToString(",")}]}"""
    }

    private fun loginJson() = """{"user":{"token":"test-token"}}"""

    /**
     * A dispatcher carrying the standard ABS surfaces. The search answers
     * `firstHits` non-matching items in the FIRST window (limit=100) and
     * `wideHits` in the wider one (limit=1000), so Inconclusive can be driven
     * exactly. The upload answers [uploadStatus].
     */
    private inner class CopyDispatcher(
        private val uploadStatus: Int = 200,
        private val searchItemId: String? = null,
        private val firstHits: Int = 0,
        private val wideHits: Int = 0,
    ) : Dispatcher() {
        var uploadRequests = 0
        var loginRequests = 0
        var audioRequests = 0
        val uploadBodies = mutableListOf<String>()
        val chapterRequests = mutableListOf<String>()

        override fun dispatch(request: RecordedRequest): MockResponse {
            return when {
                request.path!!.startsWith("/login") -> {
                    loginRequests++
                    MockResponse().setResponseCode(200).setBody(loginJson())
                }
                request.path!!.contains("/search?q=") -> {
                    val wide = request.path!!.contains("limit=1000")
                    val hits = if (wide) wideHits else firstHits
                    MockResponse().setResponseCode(200).setBody(searchJson(searchItemId, hits))
                }
                request.path!!.startsWith("/api/upload") -> {
                    uploadRequests++
                    uploadBodies.add(request.body?.readUtf8().orEmpty())
                    MockResponse().setResponseCode(uploadStatus).setBody("OK")
                }
                request.path!!.contains("/chapters") -> {
                    chapterRequests.add(request.body?.readUtf8().orEmpty())
                    MockResponse().setResponseCode(200).setBody("""{"success":true,"updated":true}""")
                }
                request.path!!.startsWith("/audio/") -> {
                    audioRequests++
                    MockResponse().setResponseCode(200).setBody(Buffer().write(ByteArray(16) { 7 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    // --- The MANDATORY pre-upload lookup (F0.6 duplicate-append) ---

    @Test
    fun preUploadLookupFoundCopiesWithoutUploading() {
        val dispatcher = CopyDispatcher(searchItemId = "item9")
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)

        enqueueCopy()
        assertEquals(WorkInfo.State.SUCCEEDED, awaitCopyFinished())

        val copy = FakeHolder.serverCopyRepository.copies.value.single()
        assertEquals(CopyStatus.COPIED, copy.status)
        assertEquals("item9", copy.itemId)
        assertEquals("no upload: the book is already on the server", 0, dispatcher.uploadRequests)
    }

    @Test
    fun preUploadLookupInconclusiveRefusesToUpload() {
        // A FULL first window (100 non-matching hits) forces the wider retry;
        // a full wider window (1000) makes the lookup INCONCLUSIVE, and the
        // copy refuses to upload instead of risking a duplicate.
        val dispatcher = CopyDispatcher(firstHits = 100, wideHits = 1000)
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)

        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(
            "the copy refuses to upload when the lookup cannot decide",
            CopyStatus.FAILED_INCONCLUSIVE,
            FakeHolder.serverCopyRepository.copies.value.single().status,
        )
        assertEquals("no upload either way", 0, dispatcher.uploadRequests)
    }

    // --- B1: a lookup that THROWS never reaches the upload; the bounded cap ---

    @Test
    fun uploadAlways500EndsPendingScanAndNeverReuploads() {
        // M1: a 500 upload answer is AMBIGUOUS (the server may have created
        // the item): the row went UPLOAD_SENT before the send, so the bounded
        // lookup poll runs and ends FAILED_PENDING_SCAN - and a user Retry
        // polls ONLY (no second upload).
        val dispatcher = CopyDispatcher(uploadStatus = 500)
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)

        enqueueCopy()
        assertEquals("the ambiguous 500 ends FAILED_PENDING_SCAN", WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED_PENDING_SCAN, FakeHolder.serverCopyRepository.copies.value.single().status)
        assertEquals("exactly one upload", 1, dispatcher.uploadRequests)
        assertFalse("the terminal state deletes the staging", stagingDir().exists())

        // The user Retry: a poll-only attempt - the upload count never moves.
        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED_PENDING_SCAN, FakeHolder.serverCopyRepository.copies.value.single().status)
        assertEquals("the retry ONLY polls", 1, dispatcher.uploadRequests)
    }

    @Test
    fun lookupFailureNeverUploadsAndTheRetryCapEndsTheJob() {
        // B1: the SEARCH answers 500 on every attempt, so the pre-upload
        // lookup THROWS - and a failed lookup NEVER reaches the upload
        // (nothing is fetched either: the lookup precedes staging). The
        // bounded retry cap ends the job.
        var searchRequests = 0
        var uploadRequests = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") -> {
                    searchRequests++
                    MockResponse().setResponseCode(500)
                }
                request.path!!.startsWith("/api/upload") -> {
                    uploadRequests++
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        seedRemoteChapter("c1", 1)

        enqueueCopy()
        assertEquals("the retry cap ends the job as FAILED", WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED, FakeHolder.serverCopyRepository.copies.value.single().status)
        assertEquals("a failed lookup NEVER uploads", 0, uploadRequests)
        assertFalse("the terminal failure deletes the staging", stagingDir().exists())
    }
    @Test
    fun stagingSurvivesRetriesAndIsDeletedInATerminalState() {
        // The staging file is fetched ONCE (M4: written to .part, validated,
        // renamed); the upload 500 is AMBIGUOUS (M1) -> the bounded scan poll
        // ends FAILED_PENDING_SCAN (terminal, staging deleted) - and a user
        // Retry runs a POLL-ONLY attempt: the audio is never re-fetched and
        // the upload never re-sent.
        var uploads = 0
        var audioFetches = 0
        val uploadBodies = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") ->
                    MockResponse().setResponseCode(200).setBody(searchJson(null))
                request.path!!.startsWith("/audio/") -> {
                    audioFetches++
                    MockResponse().setResponseCode(200).setBody(okioBuffer(ByteArray(16) { 7 }))
                }
                request.path!!.startsWith("/api/upload") -> {
                    uploads++
                    uploadBodies.add(request.body?.readUtf8().orEmpty())
                    MockResponse().setResponseCode(500)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        seedRemoteChapter("c1", 1)

        enqueueCopy()
        assertEquals("the ambiguous 500 ends FAILED_PENDING_SCAN", WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED_PENDING_SCAN, FakeHolder.serverCopyRepository.copies.value.single().status)
        assertEquals("the staging file was fetched once", 1, audioFetches)
        assertEquals("one upload", 1, uploads)
        assertTrue("the staged body carried audio", uploadBodies.single().contains(".mp3"))
        assertFalse("the terminal state deletes the staging", stagingDir().exists())

        // The user Retry: poll-only - no re-fetch, no re-upload.
        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED_PENDING_SCAN, FakeHolder.serverCopyRepository.copies.value.single().status)
        assertEquals("the poll-only retry never re-fetches", 1, audioFetches)
        assertEquals("the poll-only retry never re-uploads", 1, uploads)
    }


    @Test
    fun stagingFetchFailureNeverMarksUploadSentAndTheRetryRedoesTheLookup() {
        // Major 4 (the re-check round): the UPLOAD_SENT marker is written
        // immediately BEFORE the upload - AFTER staging. A staging fetch
        // failure leaves the row COPYING/FAILED (never UPLOAD_SENT: a book
        // that was never sent must not read as pending on the server), and a
        // Retry runs a FRESH lookup (and still never uploads).
        var searchRequests = 0
        var uploadRequests = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") -> {
                    searchRequests++
                    MockResponse().setResponseCode(200).setBody(searchJson(null))
                }
                request.path!!.startsWith("/audio/") ->
                    MockResponse().setResponseCode(404)
                request.path!!.startsWith("/api/upload") -> {
                    uploadRequests++
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        seedRemoteChapter("c1", 1)

        enqueueCopy()
        assertEquals("the cap ends the job as FAILED", WorkInfo.State.FAILED, awaitCopyFinished())
        val row = FakeHolder.serverCopyRepository.copies.value.single()
        assertEquals("a staging failure NEVER marks the row UPLOAD_SENT", CopyStatus.FAILED, row.status)
        assertEquals("nothing was uploaded", 0, uploadRequests)
        assertTrue("the lookup ran (bounded)", searchRequests >= 3)
        assertFalse("the terminal failure deletes the staging", stagingDir().exists())

        // The user Retry: a fresh copy - the lookup runs again, still no upload.
        val searchesBefore = searchRequests
        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertTrue("the Retry redoes the lookup", searchRequests > searchesBefore)
        assertEquals("still nothing uploaded", 0, uploadRequests)
    }

    @Test
    fun appCancelDuringUploadKeepsThePendingScanMarker() {
        // Blocker 2 (the re-check round): an app-requested cancel AFTER the
        // send must not delete the row - the deleted marker invited a
        // duplicate upload while the first send may still be scanning. The
        // marker row ends FAILED_PENDING_SCAN (only a COPYING row is deleted).
        val uploads = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") ->
                    MockResponse().setResponseCode(200).setBody(searchJson(null))
                request.path!!.startsWith("/api/upload") -> {
                    uploads.incrementAndGet()
                    // Hold the response open, so the cancel lands mid-send.
                    MockResponse().setResponseCode(200).setBody("OK")
                        .setBodyDelay(4, java.util.concurrent.TimeUnit.SECONDS)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        seedDownloadedChapter("c1", 1)

        enqueueCopy()
        // Cancel only after the marker is UPLOAD_SENT AND the send has reached the server;
        // the marker row alone is written a few ms before OkHttp hits the socket.
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (FakeHolder.serverCopyRepository.copies.value.singleOrNull()?.status != CopyStatus.UPLOAD_SENT ||
            uploads.get() < 1) {
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("the upload never started; last " +
                    FakeHolder.serverCopyRepository.copies.value.singleOrNull()?.status + " uploads=" + uploads.get())
            }
            meetCopyConstraints(copyKey)
            android.os.SystemClock.sleep(20)
        }
        AbsCopyWorker.cancel(context, copyKey)
        assertEquals("the cancelled job ends CANCELLED", WorkInfo.State.CANCELLED, awaitCopyFinished())
        // The row rewrite happens when the worker's coroutine unwinds (its
        // finally), a moment AFTER the work state flips to CANCELLED.
        val rowDeadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (FakeHolder.serverCopyRepository.copies.value.singleOrNull()?.status != CopyStatus.FAILED_PENDING_SCAN) {
            if (android.os.SystemClock.elapsedRealtime() > rowDeadline) {
                throw AssertionError("the cancelled row never ended FAILED_PENDING_SCAN; last " +
                    FakeHolder.serverCopyRepository.copies.value.singleOrNull()?.status)
            }
            android.os.SystemClock.sleep(20)
        }
        assertEquals(
            "the cancelled marker row ends FAILED_PENDING_SCAN, NOT deleted",
            1,
            FakeHolder.serverCopyRepository.copies.value.size,
        )

        // A Retry of that row: poll-only - no second upload.
        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals("the retry never re-uploads", 1, uploads.get())
        assertEquals(CopyStatus.FAILED_PENDING_SCAN, FakeHolder.serverCopyRepository.copies.value.single().status)
    }

    @Test
    fun aMarkerRowWithNoVisibleChaptersStillPolls() {
        // Marker-edge case 1 (the marker-edge-cases round): the visible-
        // chapters check must not write FAILED over a marker row - a FAILED
        // row invites a re-upload on the next Retry. A UPLOAD_SENT row with
        // NO visible chapter rows goes poll-only: it ends FAILED_PENDING_SCAN
        // (the lookup stays NotFound past the bound), never FAILED, and no
        // upload reaches the server.
        var searchRequests = 0
        var uploadRequests = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") -> {
                    searchRequests++
                    MockResponse().setResponseCode(200).setBody(searchJson(null))
                }
                request.path!!.startsWith("/api/upload") -> {
                    uploadRequests++
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        // No chapter rows at all - and the marker row.
        runBlocking {
            FakeHolder.serverCopyRepository.upsert(
                org.readaloud.app.domain.model.ServerCopy(
                    bookKey = copyKey,
                    status = CopyStatus.UPLOAD_SENT,
                    bookId = bookId,
                    source = source,
                    title = title,
                    author = author,
                ),
            )
        }

        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(
            "the marker row was NEVER reset to FAILED",
            CopyStatus.FAILED_PENDING_SCAN,
            FakeHolder.serverCopyRepository.copies.value.single().status,
        )
        assertEquals("nothing was uploaded", 0, uploadRequests)
        assertTrue("the poll ran against the lookup", searchRequests >= copyBackoff.scanAttempts)
    }

    // --- M1: the UPLOAD_SENT marker and the bounded scan poll ---

    @Test
    fun preUploadLookupNotFoundUploadsThenScanSurfacesItem() {
        // M1: after EVERY 200 the worker polls the lookup for the item id
        // (never COPIED with a null id). NotFound before the upload; the
        // server's scan surfaces the item for the post-upload poll.
        var uploads = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") ->
                    MockResponse().setResponseCode(200).setBody(searchJson(if (uploads == 0) null else "scanned-item"))
                request.path!!.startsWith("/api/upload") -> {
                    uploads++
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        seedDownloadedChapter("c1", 1)

        enqueueCopy()
        assertEquals(WorkInfo.State.SUCCEEDED, awaitCopyFinished())
        assertEquals(1, uploads)
        val copy = FakeHolder.serverCopyRepository.copies.value.single()
        assertEquals(CopyStatus.COPIED, copy.status)
        assertEquals("the scan-poll names the item", "scanned-item", copy.itemId)
    }

    @Test
    fun scanPollBoundExceededEndsPendingScanAndRetryOnlyPolls() {
        // M1: the upload goes out ONCE (UPLOAD_SENT written before the
        // request); the scan never surfaces the item, so the bounded poll
        // ends FAILED_PENDING_SCAN; a user Retry runs a poll-only attempt
        // that uploads NOTHING and re-ends FAILED_PENDING_SCAN.
        var uploads = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") ->
                    MockResponse().setResponseCode(200).setBody(searchJson(null))
                request.path!!.startsWith("/api/upload") -> {
                    uploads++
                    dispatcherUploadBodies.add(request.body?.readUtf8().orEmpty())
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        seedDownloadedChapter("c1", 1)

        enqueueCopy()
        assertEquals("the scan-poll bound ends FAILED_PENDING_SCAN", WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED_PENDING_SCAN, FakeHolder.serverCopyRepository.copies.value.single().status)
        assertEquals("exactly one upload for the whole book", 1, uploads)
        assertEquals("the scanned body went out once", 1, dispatcherUploadBodies.size)

        // The user Retry: a poll-only attempt (the row is UPLOAD_SENT /
        // FAILED_PENDING_SCAN) - never a second upload.
        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED_PENDING_SCAN, FakeHolder.serverCopyRepository.copies.value.single().status)
        assertEquals("the retry ONLY polls: still one upload", 1, uploads)
        assertEquals("no second scanned body", 1, dispatcherUploadBodies.size)
    }

    @Test
    fun uploadSentThenIOExceptionNeverUploadsTwice() {
        // M1: an IOException after the server already read the body is
        // AMBIGUOUS: UPLOAD_SENT is already written, so the worker polls the
        // lookup (NotFound persistently) instead of sending again.
        var uploadAttempts = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") ->
                    MockResponse().setResponseCode(200).setBody(searchJson(null))
                request.path!!.startsWith("/audio/") ->
                    MockResponse().setResponseCode(200).setBody(ByteArray(16) { 7 }.let(::okioBuffer))
                request.path!!.startsWith("/api/upload") -> {
                    uploadAttempts++
                    // The server received the whole body and the connection
                    // died before any answer: ambiguous (M1).
                    MockResponse()
                        .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        seedRemoteChapter("c1", 1)

        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED_PENDING_SCAN, FakeHolder.serverCopyRepository.copies.value.single().status)
        val attemptsAfterFirstRun = uploadAttempts

        // The user Retry: a poll-only attempt - the upload count never moves.
        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED_PENDING_SCAN, FakeHolder.serverCopyRepository.copies.value.single().status)
        assertEquals(
            "the ambiguous IOException never re-uploads",
            attemptsAfterFirstRun,
            uploadAttempts,
        )
    }

    // --- Status mapping ---

    @Test
    fun statusMaps400ToFailed() {
        val dispatcher = CopyDispatcher(uploadStatus = 400)
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)
        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED, FakeHolder.serverCopyRepository.copies.value.single().status)
    }

    @Test
    fun statusMaps403ToForbidden() {
        val dispatcher = CopyDispatcher(uploadStatus = 403)
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)
        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED_FORBIDDEN, FakeHolder.serverCopyRepository.copies.value.single().status)
    }

    @Test
    fun statusMaps404ToNotFound() {
        val dispatcher = CopyDispatcher(uploadStatus = 404)
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)
        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED_NOT_FOUND, FakeHolder.serverCopyRepository.copies.value.single().status)
    }

    @Test
    fun unauthorizedAfterOneReLoginMapsToAuthFailure() {
        val dispatcher = CopyDispatcher(uploadStatus = 401)
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)
        // The re-login needs stored credentials: the user in the settings
        // store, the password in the Keystore-backed secrets store.
        runBlocking {
            FakeHolder.settingsDataStore.updateData {
                it.toMutablePreferences().apply {
                    this[stringPreferencesKey("abs_user")] = "user"
                }
            }
            secretStore.saveSecret("pw")
        }
        enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(
            "a 401 that still surfaces after the one re-login is an auth failure",
            CopyStatus.FAILED_AUTH,
            FakeHolder.serverCopyRepository.copies.value.single().status,
        )
        assertEquals("the re-login ran exactly once", 1, dispatcher.loginRequests)
        assertEquals("the retry after the re-login still hit the upload", 2, dispatcher.uploadRequests)
    }

    @Test
    fun conflictMapsToCopiedWithItemId() {
        val dispatcher = CopyDispatcher(uploadStatus = 409, searchItemId = "item7")
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)
        enqueueCopy()
        assertEquals(WorkInfo.State.SUCCEEDED, awaitCopyFinished())
        val copy = FakeHolder.serverCopyRepository.copies.value.single()
        assertEquals(CopyStatus.COPIED, copy.status)
        assertEquals("the 409 lookup names the existing item", "item7", copy.itemId)
    }

    // --- akniga (D3) ---

    @Test
    fun aknigaUploadsSingleFileThenPostsChaptersWithBackoff() {
        val akniga = BookSource.AKNINGA.name
        val copyKeyAkniga = "$akniga:$bookId"
        runBlocking {
            database.bookDao().cacheMetadata(
                BookEntity(
                    id = bookId, source = akniga, title = title, author = author,
                    genre = null, description = null, coverUrl = null, durationMs = 90_000L,
                ),
            )
            database.chapterDao().cacheChapters(
                bookId, akniga,
                listOf(
                    ChapterEntity(
                        id = "cb-ch0", bookId = bookId, bookSource = akniga, position = 1,
                        title = "Part One", audioUrl = server.url("/audio/akniga.mp3").toString(),
                        durationMs = 60_000L, startOffsetMs = 0L,
                    ),
                    // The LAST chapter's own duration is unknown: its end must
                    // fall back to the book's ABSOLUTE duration (90s), never
                    // start + duration (60 + 90 = 150s would run past it).
                    ChapterEntity(
                        id = "cb-ch1", bookId = bookId, bookSource = akniga, position = 2,
                        title = "Part Two", audioUrl = server.url("/audio/akniga.mp3").toString(),
                        durationMs = null, startOffsetMs = 60_000L,
                    ),
                ),
            )
            database.chapterDao().updateDownloadStatus("cb-ch0", bookId, akniga, true, bookDir().resolve("cb-ch0.mp3").apply {
                parentFile!!.mkdirs(); writeBytes(ByteArray(40) { 3 })
            }.absolutePath, 100L)
        }
        var uploads = 0
        val chaptersBodies = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") ->
                    // NotFound before the upload; the scan surfaces the item
                    // for the chapters post afterwards.
                    MockResponse().setResponseCode(200).setBody(
                        if (uploads == 0) searchJson(null) else searchJson("akniga-item"),
                    )
                request.path!!.startsWith("/api/upload") -> {
                    uploads++
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                request.path!!.contains("/chapters") -> {
                    chaptersBodies.add(request.body?.readUtf8().orEmpty())
                    // The server answers 500 until its scan created the item.
                    if (chaptersBodies.size == 1) {
                        MockResponse().setResponseCode(500)
                    } else {
                        MockResponse().setResponseCode(200).setBody("""{"success":true,"updated":true}""")
                    }
                }
                else -> MockResponse().setResponseCode(404)
            }
        }

        AbsCopyWorker.enqueue(
            context = context,
            bookKey = copyKeyAkniga,
            bookId = bookId,
            source = akniga,
            title = title,
            author = author,
            keepLocal = false,
            wifiOnly = false,
            destination = copyDestination(),
        )
        val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
        var aknigaState: WorkInfo.State? = null
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val infos = copyWorkInfos(copyKeyAkniga)
            meetCopyConstraints(copyKeyAkniga)
            aknigaState = infos.firstOrNull()?.state
            if (aknigaState?.isFinished == true) break
            Thread.sleep(20)
        }
        assertEquals(WorkInfo.State.SUCCEEDED, aknigaState)

        assertEquals("akniga uploads its single file ONCE", 1, uploads)
        assertEquals("the chapters post retried the 500 and succeeded", 2, chaptersBodies.size)
        val copy = FakeHolder.serverCopyRepository.copies.value.single()
        assertEquals(CopyStatus.COPIED, copy.status)
        assertEquals("akniga-item", copy.itemId)

        // The D3 body: an OBJECT {"chapters":[{index,start,end,title}]} in
        // final order (F0.6/A2), with akniga's offsets in seconds.
        val body = chaptersBodies.last()
        assertTrue("the body is the D3 object shape", body.contains("\"chapters\""))
        assertFalse("never the raw-array body", body.trimStart().startsWith("["))
        assertTrue("chapter offsets in seconds", body.contains("\"start\":0.0") && body.contains("\"end\":60.0"))
        assertTrue("the second chapter's offset", body.contains("\"start\":60.0"))
        assertTrue(
            "the last chapter's end is the book's ABSOLUTE duration",
            body.contains("\"end\":90.0"),
        )
    }

    @Test
    fun aknigaChaptersPostIOExceptionRetriesBoundedThenFallsBack() {
        // Minor 7 (the re-check round): an IOException from the chapters post
        // is a retryable chapters failure INSIDE the bounded loop - it never
        // escapes to the outer catch (which would reschedule), and the bound
        // ends COPIED_CHAPTERS_MISSING. The upload itself happened exactly
        // once.
        val akniga = BookSource.AKNINGA.name
        val copyKeyAkniga = "$akniga:$bookId"
        runBlocking {
            database.bookDao().cacheMetadata(
                BookEntity(
                    id = bookId, source = akniga, title = title, author = author,
                    genre = null, description = null, coverUrl = null, durationMs = 90_000L,
                ),
            )
            database.chapterDao().cacheChapters(
                bookId, akniga,
                listOf(
                    ChapterEntity(
                        id = "cb-ch0", bookId = bookId, bookSource = akniga, position = 1,
                        title = "Part One", audioUrl = server.url("/audio/akniga.mp3").toString(),
                        durationMs = 90_000L, startOffsetMs = 0L,
                    ),
                ),
            )
        }
        var uploads = 0
        var chapterAttempts = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") ->
                    MockResponse().setResponseCode(200)
                        .setBody(if (uploads == 0) searchJson(null) else searchJson("akniga-item"))
                request.path!!.startsWith("/audio/") ->
                    MockResponse().setResponseCode(200).setBody(okioBuffer(ByteArray(16) { 5 }))
                request.path!!.startsWith("/api/upload") -> {
                    uploads++
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                request.path!!.contains("/chapters") -> {
                    chapterAttempts++
                    // The server reads the post and dies before answering:
                    // an IOException inside the bounded loop.
                    MockResponse()
                        .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        AbsCopyWorker.enqueue(
            context = context,
            bookKey = copyKeyAkniga,
            bookId = bookId,
            source = akniga,
            title = title,
            author = author,
            keepLocal = false,
            wifiOnly = false,
            destination = copyDestination(),
        )
        assertEquals(WorkInfo.State.SUCCEEDED, awaitCopyFinished(copyKeyAkniga))
        assertEquals("the upload happened exactly once", 1, uploads)
        assertTrue(
            "the chapters post retried the bounded loop",
            chapterAttempts >= copyBackoff.chaptersAttempts,
        )
        val copy = FakeHolder.serverCopyRepository.copies.value.single()
        assertEquals(
            "the bound ends COPIED_CHAPTERS_MISSING",
            CopyStatus.COPIED_CHAPTERS_MISSING,
            copy.status,
        )
        assertEquals("akniga-item", copy.itemId)
    }

    @Test
    fun aknigaFoundOnAnExistingItemNeverWritesToIt() {
        // B2: a plain lookup match on an EXISTING akniga book means COPIED
        // with that itemId and NO write - no upload, no chapters post.
        val akniga = BookSource.AKNINGA.name
        runBlocking {
            database.bookDao().cacheMetadata(
                BookEntity(
                    id = bookId, source = akniga, title = title, author = author,
                    genre = null, description = null, coverUrl = null, durationMs = null,
                ),
            )
            database.chapterDao().cacheChapters(
                bookId, akniga,
                listOf(
                    ChapterEntity(
                        id = "cb-ch0", bookId = bookId, bookSource = akniga, position = 1,
                        title = "Part One", audioUrl = server.url("/audio/akniga.mp3").toString(),
                        durationMs = 60_000L, startOffsetMs = 0L,
                    ),
                ),
            )
        }
        val dispatcher = CopyDispatcher(searchItemId = "existing-item")
        server.dispatcher = dispatcher

        AbsCopyWorker.enqueue(
            context = context,
            bookKey = "$akniga:$bookId",
            bookId = bookId,
            source = akniga,
            title = title,
            author = author,
            keepLocal = false,
            wifiOnly = false,
            destination = copyDestination(),
        )
        assertEquals(WorkInfo.State.SUCCEEDED, awaitCopyFinished("$akniga:$bookId"))
        val copy = FakeHolder.serverCopyRepository.copies.value.single()
        assertEquals(CopyStatus.COPIED, copy.status)
        assertEquals("existing-item", copy.itemId)
        assertEquals("no upload", 0, dispatcher.uploadRequests)
        assertTrue("no chapters post: the app did not upload this item", dispatcher.chapterRequests.isEmpty())
    }

    // --- The visible listing, the ForegroundInfo, and the constraint ---

    @Test
    fun onlyVisibleChaptersUpload() {
        // NotFound before the upload; the scan surfaces the item after it.
        var uploads = 0
        val uploadCaptures = mutableListOf<Pair<ByteArray, String>>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") ->
                    MockResponse().setResponseCode(200).setBody(searchJson(if (uploads == 0) null else "scanned-item"))
                request.path!!.startsWith("/api/upload") -> {
                    uploads++
                    uploadCaptures.add(
                        (request.body?.readByteArray() ?: ByteArray(0)) to
                            request.headers["Content-Type"].orEmpty(),
                    )
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        // BOTH rows cached in ONE re-cache, both downloaded, and only c9
        // marked stale (the F2 re-cache marker for a left-the-listing id):
        // the visible listing is [c1] and the stale row's file never uploads.
        val staleFile = File(bookDir(), "c9.mp3")
        val visibleFile = File(bookDir(), "c1.mp3")
        runBlocking {
            database.chapterDao().cacheChapters(
                bookId, source,
                listOf(
                    ChapterEntity(
                        id = "c1", bookId = bookId, bookSource = source, position = 1,
                        title = "Chapter 1", audioUrl = server.url("/audio/c1.mp3").toString(),
                        durationMs = 60_000L,
                    ),
                    ChapterEntity(
                        id = "c9", bookId = bookId, bookSource = source, position = 9,
                        title = "Stale Chapter", audioUrl = server.url("/audio/c9.mp3").toString(),
                        durationMs = 60_000L,
                    ),
                ),
            )
            bookDir().mkdirs()
            visibleFile.writeBytes(ByteArray(32) { 1 })
            staleFile.writeBytes(ByteArray(9) { 9 })
            database.chapterDao().updateDownloadStatus("c1", bookId, source, true, visibleFile.absolutePath, 100L)
            database.chapterDao().updateDownloadStatus("c9", bookId, source, true, staleFile.absolutePath, 100L)
            database.chapterDao().markStale(bookId, source, listOf("c9"))
        }

        enqueueCopy()
        assertEquals(WorkInfo.State.SUCCEEDED, awaitCopyFinished())

        assertEquals(1, uploads)
        val (body, contentType) = uploadCaptures.single()
        // The oracle parses with the REAL boundary from the recorded
        // Content-Type (OkHttp MultipartReader) and reads part headers +
        // part payloads: the random boundary - a UUID that carried "c9"
        // inside it twice on full-suite runs (d7809c93…, …80331c98) - and
        // every text part are invisible to the verdict. Requiring the SOLE
        // file part to be exactly "001 - Chapter 1.mp3" with exactly the
        // visible file's bytes is the strengthened form of "the stale kept
        // row never uploads": no part can carry the stale row's name or
        // bytes.
        assertSoleFilePart(
            body,
            contentType,
            expectedFilename = "001 - Chapter 1.mp3",
            expectedBytes = visibleFile.readBytes(),
        )
    }

    @Test
    fun aBoundaryCarryingC9IsNeverTheStaleRow() {
        // The flake that bit the full suite twice (clean bodies starting
        // `--d7809c93…` / `--998c0c53-…-943f80331c98`): the multipart
        // boundary is a random UUID and "c9" can land inside it. The oracle
        // parses with the body's own Content-Type boundary and reads part
        // headers + part payloads, so this synthetic CLEAN one-part upload
        // whose boundary carries "c9" stays green (the old whole-body
        // `contains("c9")` tripped exactly here).
        val visibleBytes = ByteArray(32) { 1 }
        val boundary = "d7809c93-1725-46c4-8eef-6eb9b387c5ec"
        val contentType = "multipart/mixed; boundary=$boundary"
        val body =
            ("--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"title\"\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n" +
                "Content-Length: 9\r\n" +
                "\r\n" +
                "Copy Book\r\n" +
                "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"files\"; filename=\"001 - Chapter 1.mp3\"\r\n" +
                "Content-Type: application/octet-stream\r\n" +
                "Content-Length: 32\r\n" +
                "\r\n").toByteArray(Charsets.US_ASCII) +
                visibleBytes +
                "\r\n--$boundary--\r\n".toByteArray(Charsets.US_ASCII)

        // The trap stays pinned: the synthetic body DOES carry c9 - inside
        // the boundary. The oracle below must stay green regardless.
        assertTrue(
            "the synthetic body still carries c9 inside the boundary",
            String(body, Charsets.US_ASCII).contains("c9"),
        )
        assertSoleFilePart(
            body,
            contentType,
            expectedFilename = "001 - Chapter 1.mp3",
            expectedBytes = visibleBytes,
        )
    }

    @Test
    fun aSpoofedTextPartNeverCountsAsTheFilePart() {
        // The oracle's negative: the expected filename AND the expected
        // bytes both ride a TEXT part (a whole-body header scan or byte
        // search passes this body), while the REAL file part carries the
        // wrong payload - the stale chapter's bytes. The part-level oracle
        // must reject exactly this.
        val visibleBytes = ByteArray(32) { 1 }
        val staleBytes = ByteArray(9) { 9 }
        val boundary = "d7809c93-1725-46c4-8eef-6eb9b387c5ec"
        val contentType = "multipart/mixed; boundary=$boundary"
        val spoofedPayload =
            "Content-Disposition: form-data; name=\"files\"; filename=\"001 - Chapter 1.mp3\"\r\n" +
                String(visibleBytes, Charsets.US_ASCII)
        val body =
            ("--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"title\"\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n" +
                "Content-Length: ${spoofedPayload.length}\r\n" +
                "\r\n" +
                "$spoofedPayload\r\n" +
                "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"files\"; filename=\"001 - Chapter 1.mp3\"\r\n" +
                "Content-Type: application/octet-stream\r\n" +
                "Content-Length: 9\r\n" +
                "\r\n").toByteArray(Charsets.US_ASCII) +
                staleBytes +
                "\r\n--$boundary--\r\n".toByteArray(Charsets.US_ASCII)

        // The spoof is real: a fake files header and the expected bytes ride
        // the text part's payload; a whole-body scanner sees both.
        assertTrue(
            "the fake files header rides the text payload",
            String(body, Charsets.US_ASCII).contains("filename=\"001 - Chapter 1.mp3\""),
        )
        // assertThrows wraps ONLY the oracle call, so the oracle's own
        // AssertionError is the one inspected below - a silent oracle (no
        // throw) fails here outright instead of tripping the spoof's own
        // failure message.
        val thrown = assertThrows(
            "the oracle must reject a spoofed upload whose real file part carries the wrong payload",
            AssertionError::class.java,
        ) {
            assertSoleFilePart(
                body,
                contentType,
                expectedFilename = "001 - Chapter 1.mp3",
                expectedBytes = visibleBytes,
            )
        }
        assertTrue(
            "the failure names the payload mismatch: ${thrown.message}",
            thrown.message!!.contains("payload"),
        )
    }

    @Test
    fun foregroundInfoIsRequestedForTheCopy() {
        val dispatcher = CopyDispatcher(searchItemId = "item9")
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)
        enqueueCopy()
        assertEquals(WorkInfo.State.SUCCEEDED, awaitCopyFinished())
        assertTrue(
            "the copy asked for its dataSync foreground notification",
            FakeHolder.foregroundInfos.any { info ->
                info.foregroundServiceType == android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            },
        )
    }

    @Test
    fun theCopyConstraintFollowsTheWifiSetting() {
        assertEquals(
            "Wi-Fi-only copies wait for UNMETERED (M19)",
            androidx.work.NetworkType.UNMETERED,
            AbsCopyWorker.requiredNetworkType(wifiOnly = true),
        )
        assertEquals(
            "other copies need plain CONNECTED",
            androidx.work.NetworkType.CONNECTED,
            AbsCopyWorker.requiredNetworkType(wifiOnly = false),
        )
    }

    // --- Destination server mismatch vs upload markers (marker-first) ---

    /**
     * Answers search NotFound so that ANY run that wrongly proceeds to a fresh
     * copy WILL upload (making a lost marker immediately visible as an upload
     * POST). Records every HTTP request line plus upload bodies and counts.
     */
    private inner class ServerMismatchRecordingDispatcher : Dispatcher() {
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val uploadBodies = java.util.concurrent.CopyOnWriteArrayList<String>()
        var uploadRequests = 0
            private set
        var searchRequests = 0
            private set
        var audioRequests = 0
            private set

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            requests.add("${request.method} $path")
            return when {
                path.startsWith("/login") ->
                    MockResponse().setResponseCode(200).setBody(loginJson())
                path.contains("/search?q=") -> {
                    searchRequests++
                    MockResponse().setResponseCode(200).setBody(searchJson(null))
                }
                path.startsWith("/api/upload") -> {
                    uploadRequests++
                    uploadBodies.add(request.body?.readUtf8().orEmpty())
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                path.startsWith("/audio/") -> {
                    audioRequests++
                    MockResponse().setResponseCode(200).setBody(okioBuffer(ByteArray(16) { 7 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }

        fun uploadPostCount(): Int = requests.count { it == "POST /api/upload" }
        fun itemPostCount(): Int = requests.count { it.startsWith("POST /api/items") }
    }

    /** A valid ABS server URL different from the currently configured MockWebServer URL. */
    private fun otherServerDestination() = AbsCopyDestination(
        serverUrl = "http://127.0.0.1:1/",
        libraryId = "other-lib",
        folderId = "other-folder",
    )

    /** Enqueues a copy and waits for THAT new work item (by id) to reach a finished state. */
    private fun enqueueAndAwaitNewWork(destination: AbsCopyDestination): WorkInfo {
        val beforeIds = copyWorkInfos(copyKey).map { it.id }.toSet()
        AbsCopyWorker.enqueue(
            context = context,
            bookKey = copyKey,
            bookId = bookId,
            source = source,
            title = title,
            author = author,
            keepLocal = false,
            wifiOnly = false,
            destination = destination,
        )
        val deadline = android.os.SystemClock.elapsedRealtime() + 60_000
        while (true) {
            meetCopyConstraints(copyKey)
            val newWork = copyWorkInfos(copyKey).firstOrNull { it.id !in beforeIds }
            if (newWork != null && newWork.state.isFinished) return newWork
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("the new copy work never finished; last state ${newWork?.state}")
            }
            android.os.SystemClock.sleep(20)
        }
    }

    @Test
    fun serverMismatchKeepsUploadSentMarkerWithZeroWritesOrUploads() {
        val dispatcher = ServerMismatchRecordingDispatcher()
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)
        val seeded = ServerCopy(
            bookKey = copyKey,
            itemId = "item-already-sent",
            status = CopyStatus.UPLOAD_SENT,
            copiedAt = 1_700_000_123_456L,
            bookId = bookId,
            source = source,
            title = title,
            author = author,
        )
        runBlocking { FakeHolder.serverCopyRepository.upsert(seeded) }

        val info = enqueueAndAwaitNewWork(otherServerDestination())

        assertEquals("mismatch on a marker row refuses non-retry", WorkInfo.State.FAILED, info.state)
        assertEquals("exactly one attempt executed (non-retry)", 1, info.runAttemptCount)
        val row = runBlocking { FakeHolder.serverCopyRepository.get(copyKey) }!!
        assertEquals("marker status must survive server mismatch", CopyStatus.UPLOAD_SENT, row.status)
        assertEquals("marker row (itemId/copiedAt/metadata) must be untouched", seeded, row)
        assertEquals("zero upload POSTs on mismatch", 0, dispatcher.uploadRequests)
        assertEquals("zero /api/upload POSTs on mismatch", 0, dispatcher.uploadPostCount())
        assertEquals("zero upload bodies on mismatch", 0, dispatcher.uploadBodies.size)
        assertEquals("zero /api/items POSTs on mismatch", 0, dispatcher.itemPostCount())
        assertEquals("zero MockWebServer requests on refused mismatch", 0, server.requestCount)
        assertEquals("zero HTTP requests of any kind on refused mismatch", 0, dispatcher.requests.size)
    }

    @Test
    fun serverMismatchKeepsFailedPendingScanMarkerWithZeroWritesOrUploads() {
        val dispatcher = ServerMismatchRecordingDispatcher()
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)
        val seeded = ServerCopy(
            bookKey = copyKey,
            itemId = "item-pending-scan",
            status = CopyStatus.FAILED_PENDING_SCAN,
            copiedAt = 1_700_000_654_321L,
            bookId = bookId,
            source = source,
            title = title,
            author = author,
        )
        runBlocking { FakeHolder.serverCopyRepository.upsert(seeded) }

        val info = enqueueAndAwaitNewWork(otherServerDestination())

        assertEquals("mismatch on FAILED_PENDING_SCAN refuses non-retry", WorkInfo.State.FAILED, info.state)
        assertEquals("exactly one attempt executed (non-retry)", 1, info.runAttemptCount)
        val row = runBlocking { FakeHolder.serverCopyRepository.get(copyKey) }!!
        assertEquals("marker status must survive server mismatch", CopyStatus.FAILED_PENDING_SCAN, row.status)
        assertEquals("marker row (itemId/copiedAt/metadata) must be untouched", seeded, row)
        assertEquals("zero upload POSTs on mismatch", 0, dispatcher.uploadRequests)
        assertEquals("zero /api/upload POSTs on mismatch", 0, dispatcher.uploadPostCount())
        assertEquals("zero upload bodies on mismatch", 0, dispatcher.uploadBodies.size)
        assertEquals("zero /api/items POSTs on mismatch", 0, dispatcher.itemPostCount())
        assertEquals("zero MockWebServer requests on refused mismatch", 0, server.requestCount)
        assertEquals("zero HTTP requests of any kind on refused mismatch", 0, dispatcher.requests.size)
    }

    @Test
    fun serverMismatchMarksUnmarkedCopyingRowFailedWithoutUploading() {
        val dispatcher = ServerMismatchRecordingDispatcher()
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)
        runBlocking {
            FakeHolder.serverCopyRepository.upsert(
                ServerCopy(
                    bookKey = copyKey,
                    itemId = "unmarked-item",
                    status = CopyStatus.COPYING,
                    copiedAt = 1_700_000_111_222L,
                    bookId = bookId,
                    source = source,
                    title = title,
                    author = author,
                ),
            )
        }

        val info = enqueueAndAwaitNewWork(otherServerDestination())

        assertEquals(WorkInfo.State.FAILED, info.state)
        assertEquals("exactly one attempt executed (non-retry)", 1, info.runAttemptCount)
        val row = runBlocking { FakeHolder.serverCopyRepository.get(copyKey) }!!
        assertEquals("an unmarked COPYING row records FAILED on server mismatch", CopyStatus.FAILED, row.status)
        assertEquals("unmarked fields stay intact", "unmarked-item", row.itemId)
        assertEquals(0, dispatcher.uploadRequests)
        assertEquals("zero /api/upload POSTs on mismatch", 0, dispatcher.uploadPostCount())
        assertEquals("zero upload bodies on mismatch", 0, dispatcher.uploadBodies.size)
        assertEquals("zero /api/items POSTs on mismatch", 0, dispatcher.itemPostCount())
        assertEquals("no upload request reached MockWebServer", 0, server.requestCount)
    }

    @Test
    fun serverMismatchRefusalThenReconnectRunsPollOnlyWithoutReuploading() {
        val dispatcher = ServerMismatchRecordingDispatcher()
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)
        val seeded = ServerCopy(
            bookKey = copyKey,
            itemId = "item-in-flight",
            status = CopyStatus.UPLOAD_SENT,
            copiedAt = 1_700_000_123_456L,
            bookId = bookId,
            source = source,
            title = title,
            author = author,
        )
        runBlocking { FakeHolder.serverCopyRepository.upsert(seeded) }

        // 1. Destination server mismatch: refused non-retry.
        val mismatchInfo = enqueueAndAwaitNewWork(otherServerDestination())
        assertEquals(WorkInfo.State.FAILED, mismatchInfo.state)
        assertEquals(1, mismatchInfo.runAttemptCount)

        // 2. Back on the matching ABS server: the surviving UPLOAD_SENT marker
        //    must turn this run poll-only (title/author scan poll, never a new
        //    upload even though the search still answers NotFound).
        val reconnectInfo = enqueueAndAwaitNewWork(copyDestination())

        assertEquals("poll-only scan bound ends non-retry FAILED", WorkInfo.State.FAILED, reconnectInfo.state)
        assertEquals("poll-only ended non-retry on its first attempt", 1, reconnectInfo.runAttemptCount)
        assertEquals(
            "poll-only after refused mismatch NEVER uploads a second time",
            0,
            dispatcher.uploadRequests,
        )
        assertEquals("zero upload POSTs after reconnect", 0, dispatcher.uploadPostCount())
        assertEquals("zero upload bodies after reconnect", 0, dispatcher.uploadBodies.size)
        assertEquals("no audio fetched for a re-upload", 0, dispatcher.audioRequests)
        assertTrue(
            "poll-only ran the title/author scan lookup on the matching server",
            dispatcher.searchRequests >= copyBackoff.scanAttempts,
        )
        val rowAfter = runBlocking { FakeHolder.serverCopyRepository.get(copyKey) }!!
        assertEquals(
            "marker-family status stays poll-only (never plain FAILED)",
            CopyStatus.FAILED_PENDING_SCAN,
            rowAfter.status,
        )
    }
}
