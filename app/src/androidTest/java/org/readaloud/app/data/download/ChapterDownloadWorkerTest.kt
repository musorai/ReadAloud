package org.readaloud.app.data.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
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
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.service.PlaybackSessionHolder
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import org.readaloud.app.testing.awaitFinishedWork
import java.io.File
import java.util.UUID

/**
 * The F4.1/F4.2 worker contract (review remediation plan, findings C4/H13/M19/
 * M23 + F4.11): one UNIT per work item (chapters sharing one audio file), the
 * stable unit key never the URL, `.part` writes with an atomic rename, Range
 * resume only from the `.part` file, captive-portal HTML rejected, the H14
 * 416 recovery probe, H13's chain flag, the CONNECTED constraint, and the
 * foreground fallback (the test graph binds the restricted starter - every
 * test here runs WITHOUT the foreground). MockWebServer plays the audio
 * server; the F0.3 WorkManager test rule drives the real worker through Hilt.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class ChapterDownloadWorkerTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @Inject
    lateinit var database: ReadAloudDatabase

    @Inject
    lateinit var chapterDao: ChapterDao

    private lateinit var server: MockWebServer
    private lateinit var workManager: WorkManager

    private val bookId = "wbook"
    private val source = "LIBRIVOX"

    @Before
    fun setUp() {
        hiltRule.inject()
        FakeHolder.reset()
        server = MockWebServer()
        server.start()
        workManager = WorkManager.getInstance(ApplicationProvider.getApplicationContext())
        // Each test starts with an empty downloads directory: leftover unit
        // files from another test would trigger the H14 recovery probe and
        // consume this test's enqueued responses.
        File(context.filesDir, "downloads").deleteRecursively()
        seedBook()
    }

    @After
    fun tearDown() {
        server.shutdown()
        File(context.filesDir, "downloads").deleteRecursively()
    }

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun bookDir(): File = File(File(context.filesDir, "downloads/$source"), bookId)

    private fun targetFile(chapterId: String): File = File(bookDir(), "$chapterId.mp3")

    private fun seedBook(sourceName: String = source, bookIdValue: String = bookId, sourceUrl: String? = null) {
        runBlocking {
            database.bookDao().insertOrIgnore(
                BookEntity(
                    id = bookIdValue, source = sourceName, title = "Book", author = "Author",
                    genre = null, description = null, coverUrl = null, durationMs = null,
                    sourceUrl = sourceUrl,
                ),
            )
        }
    }

    private fun seedChapters(vararg chapters: ChapterEntity) {
        runBlocking { chapterDao.cacheChapters(bookId, source, chapters.toList()) }
    }

    private fun chapterRow(
        id: String,
        position: Int,
        audioUrl: String,
        bookSource: String = source,
    ) = ChapterEntity(
        id = id, bookId = bookId, bookSource = bookSource, position = position,
        title = "Chapter $id", audioUrl = audioUrl, durationMs = 60_000L,
    )

    /**
     * Enqueues one unit download like the repository does. The request carries
     * the CONNECTED constraint (M19), so the test driver must satisfy it.
     */
    private fun enqueueUnit(
        unitKey: String,
        chain: Boolean = false,
        sourceName: String = source,
        bookIdValue: String = bookId,
    ): UUID {
        val request = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookIdValue,
                    ChapterDownloadWorker.KEY_SOURCE to sourceName,
                    ChapterDownloadWorker.KEY_UNIT_KEY to unitKey,
                    ChapterDownloadWorker.KEY_CHAIN to chain,
                ),
            )
            .addTag(ChapterDownloadWorker.workTag(bookIdValue, sourceName))
            .addTag(ChapterDownloadWorker.bookTag(bookIdValue))
            .build()
        val id = request.id
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName(bookIdValue, sourceName, unitKey),
            ExistingWorkPolicy.KEEP,
            request,
        )
        WorkManagerTestInitHelper.getTestDriver(context)?.setAllConstraintsMet(id)
        return id
    }

    /** Satisfies the CONNECTED constraint (M19) for every unfinished work under [tag]. */
    private fun meetConstraints(tag: String) {
        val driver = WorkManagerTestInitHelper.getTestDriver(context) ?: return
        workManager.getWorkInfosByTag(tag).get().forEach { info ->
            if (!info.state.isFinished) driver.setAllConstraintsMet(info.id)
        }
    }

    /** The repository path for whole-book downloads (F4.1 downloadBook). */
    private fun repository(): DownloadRepositoryImpl = DownloadRepositoryImpl(
        database.chapterDao(),
        database.bookDao(),
        FakeHolder.settingsRepository,
        PlaybackSessionHolder(),
        context,
    )

    private fun bytesResponse(body: ByteArray): MockResponse =
        MockResponse().setResponseCode(200).setBody(Buffer().write(body))

    /** Polls the unique work [name] until it exists and is finished. */
    private fun awaitUniqueFinished(
        name: String,
        sourceName: String = source,
        bookIdValue: String = bookId,
    ): WorkInfo {
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val info = workManager.getWorkInfosForUniqueWork(name).get().firstOrNull()
            if (info != null) {
                // Chain members are enqueued by the running worker with the
                // CONNECTED constraint (M19): satisfy it for each new item.
                meetConstraints(ChapterDownloadWorker.workTag(bookIdValue, sourceName))
                meetConstraints(ChapterDownloadWorker.bookTag(bookIdValue))
                if (info.state.isFinished) return info
            }
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("unique work $name did not finish; last ${info?.state}")
            }
            Thread.sleep(20)
        }
    }

    // --- The F1.5/H14 recovery probe (kept from F1, adapted to units) ---

    @Test
    fun four16WithMatchingTotalMarksTheChapterDownloadedAndChains() {
        val target = targetFile("c1")
        target.parentFile!!.mkdirs()
        val original = ByteArray(100) { 'A'.code.toByte() }
        target.writeBytes(original)
        seedChapters(
            chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()),
            chapterRow("c2", 2, server.url("/audio/c2.mp3").toString()),
        )
        // The server answers "you already have the whole file" for c1 ...
        server.enqueue(
            MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */100"),
        )
        // ... and serves c2 normally (the chain continues).
        server.enqueue(bytesResponse(ByteArray(10) { 'B'.code.toByte() }))

        val id = enqueueUnit("c1", chain = true)
        val info = workManager.awaitFinishedWork(id)
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        runBlocking {
            val row = chapterDao.getChapter("c1")!!
            assertTrue("the complete local file is marked downloaded", row.isDownloaded)
            assertEquals(target.absolutePath, row.localPath)
        }
        assertEquals("the file was not rewritten", 100, target.length())

        // The chain: c2 was enqueued by chainNext and finished (poll by unique
        // name: the enqueue happens inside the finished worker's doWork).
        val c2 = awaitUniqueFinished(ChapterDownloadWorker.workName(bookId, source, "c2"))
        assertEquals(WorkInfo.State.SUCCEEDED, c2.state)
        val c2File = targetFile("c2")
        runBlocking {
            assertTrue(chapterDao.getChapter("c2")!!.isDownloaded)
        }
        assertEquals(10, c2File.length())
    }

    @Test
    fun four16WithDifferentTotalRestartsWithoutRange() {
        val target = targetFile("c1")
        target.parentFile!!.mkdirs()
        target.writeBytes("stale".toByteArray())
        seedChapters(chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()))
        val body = "0123456789".toByteArray()
        server.enqueue(
            MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */10"),
        )
        server.enqueue(bytesResponse(body))

        val id = enqueueUnit("c1")
        val info = workManager.awaitFinishedWork(id)
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        runBlocking {
            assertTrue(chapterDao.getChapter("c1")!!.isDownloaded)
        }
        // Request 1: the recovery probe carries a Range; request 2 is the
        // fresh plain GET after the total mismatch.
        val first = server.takeRequest()
        assertEquals("bytes=5-", first.getHeader("Range"))
        val second = server.takeRequest()
        assertEquals("the re-request continues without a Range header", null, second.getHeader("Range"))
        assertEquals(
            "content=<${String(target.readBytes())}> len=${target.length()}",
            String(body), String(target.readBytes()),
        )
    }

    @Test
    fun four16WithoutContentRangeRestartsWithoutRange() {
        val target = targetFile("c1")
        target.parentFile!!.mkdirs()
        target.writeBytes("stale".toByteArray())
        seedChapters(chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()))
        val body = "abcdefghij".toByteArray()
        server.enqueue(MockResponse().setResponseCode(416)) // no Content-Range at all
        server.enqueue(bytesResponse(body))

        val id = enqueueUnit("c1")
        val info = workManager.awaitFinishedWork(id)
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        runBlocking {
            assertTrue(chapterDao.getChapter("c1")!!.isDownloaded)
        }
        server.takeRequest()
        val second = server.takeRequest()
        assertEquals(null, second.getHeader("Range"))
        assertEquals(
            "content=<${String(target.readBytes())}> len=${target.length()}",
            String(body), String(target.readBytes()),
        )
    }

    @Test
    fun second416OnThePlainGetFailsWithoutLooping() {
        val target = targetFile("c1")
        target.parentFile!!.mkdirs()
        target.writeBytes("stale".toByteArray())
        seedChapters(chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()))
        // Request 1: the H14 recovery probe (ranged) - the total mismatch says
        // the file is not complete. Requests 2 and 3: the fetch's plain GET
        // (416, one bounded restart) and the single re-request (416 again) -
        // deterministic breakage: fail, never loop.
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */10"))
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */10"))
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */10"))

        val id = enqueueUnit("c1")
        val info = workManager.awaitFinishedWork(id)
        assertEquals(WorkInfo.State.FAILED, info.state)

        // Exactly three requests: the probe and the two plain GETs.
        assertNotNull(server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS))
        assertNotNull(server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS))
        assertNotNull(server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS))
        assertNull("no fourth request: the worker must not loop on 416", server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS))
        runBlocking {
            assertTrue("the chapter stays unflagged", !chapterDao.getChapter("c1")!!.isDownloaded)
        }
    }

    // --- F4.2: .part writes, resume, validation ---

    @Test
    fun resumesFromThePartFileWithAValidated206() {
        val part = File(bookDir(), "c1.part")
        part.parentFile!!.mkdirs()
        part.writeBytes("01234".toByteArray())
        seedChapters(chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()))
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 5-9/10")
                .setBody(Buffer().write("56789".toByteArray())),
        )

        val id = enqueueUnit("c1")
        val info = workManager.awaitFinishedWork(id)
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        val target = targetFile("c1")
        assertEquals("the .part was completed and renamed atomically", "0123456789", String(target.readBytes()))
        assertFalse("the .part file is gone after the rename", part.exists())
        runBlocking {
            val row = chapterDao.getChapter("c1")!!
            assertTrue(row.isDownloaded)
            assertEquals(target.absolutePath, row.localPath)
        }
        assertEquals("the resume continued at the .part length", "bytes=5-", server.takeRequest().getHeader("Range"))
    }

    @Test
    fun a206WithAWrongContentRangeStartRestartsWithoutRange() {
        val part = File(bookDir(), "c1.part")
        part.parentFile!!.mkdirs()
        part.writeBytes("01234".toByteArray())
        seedChapters(chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()))
        val body = "abcdefghij".toByteArray()
        // The server resumes somewhere else: the local bytes cannot be trusted.
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 9-9/10")
                .setBody(Buffer().write("z".toByteArray())),
        )
        server.enqueue(bytesResponse(body))

        val id = enqueueUnit("c1")
        val info = workManager.awaitFinishedWork(id)
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        assertEquals("bytes=5-", server.takeRequest().getHeader("Range"))
        assertEquals("the restart is a plain GET", null, server.takeRequest().getHeader("Range"))
        assertEquals(String(body), String(targetFile("c1").readBytes()))
    }

    @Test
    fun captivePortalHtmlIsRejectedAndRetried() {
        seedChapters(chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<html><body>Please sign in to the Wi-Fi network</body></html>"),
        )

        val id = enqueueUnit("c1")
        val retried = awaitRetried(id)
        assertEquals(WorkInfo.State.ENQUEUED, retried.state)
        assertEquals("the retry is the second run", 1, retried.runAttemptCount)
        runBlocking {
            assertTrue("the HTML answer never marks the chapter downloaded", !chapterDao.getChapter("c1")!!.isDownloaded)
        }
        assertFalse("the HTML was rejected before any byte was written", targetFile("c1").exists())
    }

    @Test
    fun ioErrorDuringTheBodyIsRetriedNotFailed() {
        seedChapters(chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()))
        // Every attempt (the shared client's RetryInterceptor makes three)
        // disconnects mid-body: the worker must treat it as transient and
        // return retry, keeping the partial .part file for a Range resume.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .setBody("0123456789")
                    .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        }

        val id = enqueueUnit("c1")
        val retried = awaitRetried(id)
        assertEquals(WorkInfo.State.ENQUEUED, retried.state)
        assertEquals("the retry is the second run", 1, retried.runAttemptCount)

        runBlocking {
            assertTrue("the chapter is not marked downloaded on a failed attempt", !chapterDao.getChapter("c1")!!.isDownloaded)
        }
        assertTrue("the partial .part is kept for the Range resume", File(bookDir(), "c1.part").exists())
    }

    // --- H13: the chain flag ---

    @Test
    fun singleChapterDownloadDoesNotChain() {
        seedChapters(
            chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()),
            chapterRow("c2", 2, server.url("/audio/c2.mp3").toString()),
        )
        server.enqueue(bytesResponse(ByteArray(10) { 'A'.code.toByte() }))

        val id = enqueueUnit("c1", chain = false)
        val info = workManager.awaitFinishedWork(id)
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        runBlocking {
            assertTrue(chapterDao.getChapter("c1")!!.isDownloaded)
            assertTrue("c2 stays unflagged", !chapterDao.getChapter("c2")!!.isDownloaded)
        }
        // Exactly one request (the unit's own fetch): no chain into c2.
        assertNotNull(server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS))
        assertNull(
            "H13: a single-chapter download never enqueues the next unit",
            server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS),
        )
    }

    // --- F4.1: units ---

    @Test
    fun aknigaBookDownloadsOneUnitForAllChapters() {
        val aknigaSource = BookSource.AKNINGA.name
        seedBook(sourceName = aknigaSource)
        val audioUrl = server.url("/audio/akniga-book.mp3").toString()
        val rows = (0 until 3).map { index ->
            ChapterEntity(
                id = "wbook-ch$index",
                bookId = bookId,
                bookSource = aknigaSource,
                position = index + 1,
                title = "Chapter ${index + 1}",
                audioUrl = audioUrl,
                durationMs = 60_000L,
                startOffsetMs = index * 60_000L,
            )
        }
        runBlocking { chapterDao.cacheChapters(bookId, aknigaSource, rows) }
        server.enqueue(bytesResponse(ByteArray(30) { 'A'.code.toByte() }))

        val repo = repository()
        runBlocking { repo.downloadBook(bookId, BookSource.AKNINGA, rows.map { it.toDomain() }) }

        // ONE work item for the whole book (the shared file is ONE unit; the
        // key is the lowest chapter id), and it downloads the file once.
        val info = awaitUniqueFinished(
            ChapterDownloadWorker.workName(bookId, aknigaSource, "wbook-ch0"),
            sourceName = aknigaSource,
        )
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)
        val singleRequest = server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS)
        assertNotNull("the shared file is fetched once", singleRequest)
        assertNull("no second request: the shared file is fetched once", server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS))

        val file = File(File(context.filesDir, "downloads/$aknigaSource/$bookId"), "wbook-ch0.mp3")
        assertEquals(30, file.length())
        runBlocking {
            rows.forEach { row ->
                val stored = chapterDao.getChapter(row.id)!!
                assertTrue("${row.id} is downloaded", stored.isDownloaded)
                assertEquals("all chapters of the unit share one local path", file.absolutePath, stored.localPath)
            }
        }
    }

    @Test
    fun knigavuheRotatedUrlRefreshKeepsThePartNameAndResumes() {
        val kvSource = BookSource.KNIGAVUHE.name
        seedBook(sourceName = kvSource, bookIdValue = "kvbook", sourceUrl = server.url("/book/kvbook/").toString())
        val chapter = ChapterEntity(
            id = "kvbook-tr1", bookId = "kvbook", bookSource = kvSource, position = 1,
            title = "Track 1", audioUrl = server.url("/audio/old1.mp3").toString(), durationMs = 60_000L,
        )
        runBlocking { chapterDao.cacheChapters("kvbook", kvSource, listOf(chapter)) }
        // A partial .part exists from the previous run.
        val part = File(File(context.filesDir, "downloads/$kvSource/kvbook"), "kvbook-tr1.part")
        part.parentFile!!.mkdirs()
        part.writeBytes("012".toByteArray())

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.startsWith("/audio/old1.mp3") ->
                    MockResponse().setResponseCode(404)
                request.path!!.startsWith("/book/kvbook/") -> MockResponse().setResponseCode(200).setBody(
                    """
                    <html><head><title>kv</title></head><body>
                    <script>new BookPlayer(1, [{"id":1,"title":"Track 1","url":"${server.url("/audio/fresh1.mp3")}","error":0,"duration":10,"duration_float":10.0}]);</script>
                    </body></html>
                    """.trimIndent(),
                )
                request.path!!.startsWith("/audio/fresh1.mp3") ->
                    MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes 3-9/10")
                        .setBody(Buffer().write("3456789".toByteArray()))
                else -> MockResponse().setResponseCode(404)
            }
        }

        val id = enqueueUnit("kvbook-tr1", sourceName = kvSource, bookIdValue = "kvbook")
        val info = workManager.awaitFinishedWork(id)
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        val target = File(File(context.filesDir, "downloads/$kvSource/kvbook"), "kvbook-tr1.mp3")
        assertEquals("the file kept the UNIT-KEY name across the URL rotation", "0123456789", String(target.readBytes()))
        assertFalse(part.exists())
        // Request 1: the OLD url, plain GET (no .part resume knowledge yet).
        val first = server.takeRequest()
        assertTrue(
            "first request was ${first.path}",
            first.path!!.startsWith("/audio/old1.mp3"),
        )
        // Request 2: the rotation refresh fetches the book page.
        val page = server.takeRequest()
        assertTrue("second request was ${page.path}", page.path!!.startsWith("/book/kvbook/"))
        // Request 3: the FRESH url resumes at the .part length - the rotation
        // refresh kept the resume state.
        val second = server.takeRequest()
        assertTrue("third request was ${second.path}", second.path!!.startsWith("/audio/fresh1.mp3"))
        assertEquals("bytes=3-", second.getHeader("Range"))
        runBlocking {
            val row = chapterDao.getChapter("kvbook-tr1")!!
            assertTrue(row.isDownloaded)
            assertEquals(target.absolutePath, row.localPath)
        }
    }

    @Test
    fun foregroundRestrictedStillDownloadsAsAPlainWorker() {
        // The test graph binds the RESTRICTED foreground starter (F4.2): the
        // worker must complete the download without the foreground service.
        seedChapters(chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()))
        val body = ByteArray(64) { (it % 7).toByte() }
        server.enqueue(bytesResponse(body))

        val id = enqueueUnit("c1")
        val info = workManager.awaitFinishedWork(id)
        assertEquals("the fallback path completes the download", WorkInfo.State.SUCCEEDED, info.state)
        assertEquals(String(body), String(targetFile("c1").readBytes()))
        runBlocking { assertTrue(chapterDao.getChapter("c1")!!.isDownloaded) }
    }

    /** Polls until the work has come back as ENQUEUED with a retry counted. */
    private fun awaitRetried(id: java.util.UUID): WorkInfo {
        val deadline = android.os.SystemClock.elapsedRealtime() + 20_000
        while (true) {
            val info = workManager.getWorkInfoById(id).get()
            if (info != null && info.state == WorkInfo.State.ENQUEUED && info.runAttemptCount >= 1) return info
            if (info != null && info.state.isFinished) {
                throw AssertionError("work reached terminal state ${info.state}; a retry was expected")
            }
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("work $id was not retried in time; last state ${info?.state}")
            }
            Thread.sleep(20)
        }
    }
}
