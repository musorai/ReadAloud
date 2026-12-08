package org.readaloud.app.data.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import java.io.File

/**
 * The F4.8 copy-worker contract (review remediation plan, finding H12): the
 * MANDATORY pre-upload title/author lookup (Found copies without uploading,
 * Inconclusive refuses, NotFound uploads), the status mapping (400/403/404,
 * 401-after-one-re-login, 409 -> lookup -> COPIED with itemId), bounded
 * retries with staging kept ACROSS retries and deleted only in a terminal
 * state, the akniga single upload + the D3 chapters post with the
 * 500-until-scan backoff, and the visible-listing upload rule. MockWebServer
 * plays the ABS server; the F0.3 WorkManager test rule drives the real worker
 * through Hilt with the graph's AbsClient (whose base URL is the seeded
 * `abs_url` of the pinned settings DataStore).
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

    @Before
    fun setUp() {
        hiltRule.inject()
        FakeHolder.reset()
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
                    this[stringPreferencesKey("abs_url")] =
                        server.url("/").toString()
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
            database.chapterDao().updateDownloadStatus(id, true, file.absolutePath, 100L)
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
        )
        // M19: the CONNECTED constraint is satisfied by the test driver.
        WorkManagerTestInitHelper.getTestDriver(context)?.let { driver ->
            workManager.getWorkInfosForUniqueWork(AbsCopyWorker.workName(copyKey)).get()
                .filter { !it.state.isFinished }
                .forEach { driver.setAllConstraintsMet(it.id) }
        }
    }

    /** Satisfies the CONNECTED constraint (M19) for the copy's pending work. */
    private fun meetCopyConstraints(uniqueName: String) {
        val driver = WorkManagerTestInitHelper.getTestDriver(context) ?: return
        workManager.getWorkInfosForUniqueWork(uniqueName).get()
            .filter { !it.state.isFinished }
            .forEach { driver.setAllConstraintsMet(it.id) }
    }

    /** Polls the copy's unique work until it is finished and returns the state. */
    private fun awaitCopyFinished(uniqueName: String = AbsCopyWorker.workName(copyKey)): WorkInfo.State {
        val deadline = android.os.SystemClock.elapsedRealtime() + 60_000
        while (true) {
            val info = workManager
                .getWorkInfosForUniqueWork(uniqueName).get()
                .firstOrNull()
            if (info != null) meetCopyConstraints(uniqueName)
            if (info != null && info.state.isFinished) return info.state
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("the copy never finished; last ${info?.state}")
            }
            Thread.sleep(20)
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
     * `hits` non-matching items in the FIRST window (limit=100) and `wideHits`
     * in the wider one (limit=1000), so Inconclusive can be driven exactly.
     */
    private inner class CopyDispatcher(
        private val uploadStatus: Int = 200,
        private val searchItemId: String? = null,
        private val firstHits: Int = 0,
        private val wideHits: Int = 0,
        private val chaptersStatuses: List<Int> = emptyList(),
    ) : Dispatcher() {
        var uploadRequests = 0
        var loginRequests = 0
        var searchRequests = 0
        val uploadBodies = mutableListOf<String>()
        val chapterRequests = mutableListOf<String>()
        var audioRequests = 0

        override fun dispatch(request: RecordedRequest): MockResponse = when {
            request.path!!.startsWith("/login") -> {
                loginRequests++
                MockResponse().setResponseCode(200).setBody(loginJson())
            }
            request.path!!.contains("/search?q=") -> {
                searchRequests++
                val wide = request.path!!.contains("limit=1000")
                val hits = if (wide) wideHits else firstHits
                val body = searchJson(searchItemId, hits)
                android.util.Log.w("AbsCopyDbg", "search path=" + request.path + " body=" + body.take(160))
                MockResponse().setResponseCode(200).setBody(body)
            }
            request.path!!.startsWith("/api/upload") -> {
                uploadRequests++
                uploadBodies.add(request.body?.readUtf8().orEmpty())
                MockResponse().setResponseCode(uploadStatus).setBody("OK")
            }
            request.path!!.contains("/chapters") -> {
                chapterRequests.add(request.body?.readUtf8().orEmpty())
                val status = chaptersStatuses.getOrElse(chapterRequests.size - 1) { 200 }
                MockResponse().setResponseCode(status).setBody("""{"success":true,"updated":true}""")
            }
            request.path!!.startsWith("/audio/") -> {
                audioRequests++
                MockResponse().setResponseCode(200).setBody(ByteArray(16) { 7 }.let(::okioBuffer))
            }
            else -> MockResponse().setResponseCode(404)
        }

        private fun okioBuffer(bytes: ByteArray) = okio.Buffer().write(bytes)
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

    @Test
    fun preUploadLookupNotFoundUploads() {
        val dispatcher = CopyDispatcher(searchItemId = null)
        server.dispatcher = dispatcher
        seedDownloadedChapter("c1", 1)

        enqueueCopy()
        assertEquals(WorkInfo.State.SUCCEEDED, awaitCopyFinished())
        assertEquals(1, dispatcher.uploadRequests)
        assertEquals(CopyStatus.COPIED, FakeHolder.serverCopyRepository.copies.value.single().status)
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

    // --- Retries, staging, and the bounded cap ---

    @Test
    fun stagingSurvivesRetriesAndIsDeletedInATerminalState() {
        // Upload 500 (exists, but the scan never surfaces the item) on the
        // first attempt, 200 on the second: the retry REUSES the staged file
        // (the audio is fetched exactly once) and the terminal success
        // deletes the staging.
        var uploads = 0
        val dispatcher = CopyDispatcher()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.contains("/search?q=") ->
                    MockResponse().setResponseCode(200).setBody(searchJson(null))
                request.path!!.startsWith("/api/upload") -> {
                    uploads++
                    MockResponse().setResponseCode(if (uploads == 1) 500 else 200).setBody("OK")
                }
                request.path!!.startsWith("/audio/") -> {
                    // The staged file from attempt 1 is reused: exactly one
                    // fetch across BOTH attempts proves the survival.
                    dispatcher.audioRequests++
                    MockResponse().setResponseCode(200).setBody(okio.Buffer().write(ByteArray(16) { 7 }))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        seedRemoteChapter("c1", 1)

        enqueueCopy()
        assertEquals(WorkInfo.State.SUCCEEDED, awaitCopyFinished())
        assertEquals("the retry reused the staged file: one fetch for two attempts", 1, dispatcher.audioRequests)
        assertEquals(2, uploads)
        assertFalse("the terminal state deletes the staging", stagingDir().exists())
        assertEquals(CopyStatus.COPIED, FakeHolder.serverCopyRepository.copies.value.single().status)
    }

    @Test
    fun theRetryCapEndsTheJob() {
        val dispatcher = CopyDispatcher(uploadStatus = 500)
        server.dispatcher = dispatcher
        seedRemoteChapter("c1", 1)

        enqueueCopy()
        assertEquals("the retry cap ends the job as FAILED", WorkInfo.State.FAILED, awaitCopyFinished())
        assertEquals(CopyStatus.FAILED, FakeHolder.serverCopyRepository.copies.value.single().status)
        assertEquals(
            "bounded: the initial attempt plus MAX_RETRIES retries",
            4,
            dispatcher.uploadRequests,
        )
        assertFalse("the terminal failure deletes the staging", stagingDir().exists())
    }

    // --- akniga: one upload + the D3 chapters post ---

    @Test
    fun aknigaUploadsSingleFileThenPostsChaptersWithBackoff() {
        val akniga = BookSource.AKNINGA.name
        val copyKeyAkniga = "$akniga:$bookId"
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
                    ChapterEntity(
                        id = "cb-ch1", bookId = bookId, bookSource = akniga, position = 2,
                        title = "Part Two", audioUrl = server.url("/audio/akniga.mp3").toString(),
                        durationMs = 60_000L, startOffsetMs = 60_000L,
                    ),
                ),
            )
            database.chapterDao().updateDownloadStatus("cb-ch0", true, bookDir().resolve("cb-ch0.mp3").apply {
                parentFile!!.mkdirs(); writeBytes(ByteArray(40) { 3 })
            }.absolutePath, 100L)
        }
        var uploads = 0
        val chaptersBodies = mutableListOf<String>()
        val audioRequests = { count: Int -> count }
        var audioCount = 0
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
        )
        val deadline = android.os.SystemClock.elapsedRealtime() + 60_000
        while (true) {
            val info = workManager
                .getWorkInfosForUniqueWork(AbsCopyWorker.workName(copyKeyAkniga)).get()
                .firstOrNull()
            if (info != null && info.state.isFinished) {
                assertEquals(WorkInfo.State.SUCCEEDED, info.state)
                break
            }
            meetCopyConstraints(AbsCopyWorker.workName(copyKeyAkniga))
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("the akniga copy never finished; last ${info?.state}")
            }
            Thread.sleep(20)
        }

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
    }

    @Test
    fun onlyVisibleChaptersUpload() {
        val dispatcher = CopyDispatcher(searchItemId = null)
        server.dispatcher = dispatcher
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
            database.chapterDao().updateDownloadStatus("c1", true, visibleFile.absolutePath, 100L)
            database.chapterDao().updateDownloadStatus("c9", true, staleFile.absolutePath, 100L)
            database.chapterDao().markStale(bookId, source, listOf("c9"))
        }

        enqueueCopy()
        assertEquals(WorkInfo.State.SUCCEEDED, awaitCopyFinished())

        assertEquals(1, dispatcher.uploadBodies.size)
        val body = dispatcher.uploadBodies.single()
        assertTrue("the visible chapter uploads", body.contains("001 - Chapter 1.mp3"))
        assertFalse("the stale kept row never uploads", body.contains("c9"))
    }
}
