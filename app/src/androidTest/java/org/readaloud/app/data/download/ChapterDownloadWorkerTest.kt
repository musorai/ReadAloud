package org.readaloud.app.data.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import org.readaloud.app.testing.awaitFinishedWork
import java.io.File
import java.util.UUID

/**
 * The F1.5 worker contract (review remediation plan, finding H14): a 416 whose
 * Content-Range total equals the local file length marks the chapter downloaded
 * and continues the chain (the recovery path for the C1 victims: rows lost,
 * files intact); any other 416 deletes the file and re-requests WITHOUT the
 * Range header inside the same doWork. The F0.3 WorkManager test rule drives
 * the real worker through Hilt; MockWebServer plays the audio server.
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
        seedBook()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun targetFile(chapterId: String): File =
        File(File(context.filesDir, "downloads/$source/$bookId"), "$chapterId.mp3")

    private fun seedBook() {
        runBlocking {
            database.bookDao().insertOrIgnore(
                BookEntity(
                    id = bookId, source = source, title = "Book", author = "Author",
                    genre = null, description = null, coverUrl = null, durationMs = null,
                ),
            )
        }
    }

    private fun seedChapters(vararg chapters: ChapterEntity) {
        runBlocking { chapterDao.cacheChapters(bookId, source, chapters.toList()) }
    }

    private fun chapterRow(id: String, position: Int, audioUrl: String) = ChapterEntity(
        id = id, bookId = bookId, bookSource = source, position = position,
        title = "Chapter $id", audioUrl = audioUrl, durationMs = 60_000L,
    )

    private fun enqueueChapter(chapterId: String, audioUrl: String): UUID {
        val request = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookId,
                    ChapterDownloadWorker.KEY_SOURCE to source,
                    ChapterDownloadWorker.KEY_CHAPTER_ID to chapterId,
                    ChapterDownloadWorker.KEY_AUDIO_URL to audioUrl,
                ),
            )
            .addTag(ChapterDownloadWorker.bookTag(bookId))
            .build()
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName(bookId, chapterId),
            ExistingWorkPolicy.KEEP,
            request,
        )
        return request.id
    }

    private fun bytesResponse(body: ByteArray): MockResponse =
        MockResponse().setResponseCode(200).setBody(Buffer().write(body))

    /** Polls the unique work [name] until it exists and is finished. */
    private fun awaitUniqueFinished(name: String): WorkInfo {
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val info = workManager.getWorkInfosForUniqueWork(name).get().firstOrNull()
            if (info != null && info.state.isFinished) return info
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("unique work $name did not finish; last ${info?.state}")
            }
            Thread.sleep(20)
        }
    }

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

        val id = enqueueChapter("c1", server.url("/audio/c1.mp3").toString())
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
        val c2 = awaitUniqueFinished(ChapterDownloadWorker.workName(bookId, "c2"))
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

        val id = enqueueChapter("c1", server.url("/audio/c1.mp3").toString())
        val info = workManager.awaitFinishedWork(id)
        assertEquals(WorkInfo.State.SUCCEEDED, info.state)

        runBlocking {
            assertTrue(chapterDao.getChapter("c1")!!.isDownloaded)
        }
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

        val id = enqueueChapter("c1", server.url("/audio/c1.mp3").toString())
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
        // First 416 restarts without Range (different total); the SECOND 416
        // on the plain GET is deterministic breakage: fail, never loop.
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */10"))
        server.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */10"))

        val id = enqueueChapter("c1", server.url("/audio/c1.mp3").toString())
        val info = workManager.awaitFinishedWork(id)
        assertEquals(WorkInfo.State.FAILED, info.state)

        // Exactly two requests: the ranged one and the single plain re-request.
        assertNotNull(server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS))
        assertNotNull(server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS))
        assertNull("no third request: the worker must not loop on 416", server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS))
        runBlocking {
            assertTrue("the chapter stays unflagged", !chapterDao.getChapter("c1")!!.isDownloaded)
        }
    }

    @Test
    fun ioErrorDuringTheBodyIsRetriedNotFailed() {
        val target = targetFile("c1")
        target.parentFile!!.mkdirs()
        seedChapters(chapterRow("c1", 1, server.url("/audio/c1.mp3").toString()))
        // Every attempt (the shared client's RetryInterceptor makes three)
        // disconnects mid-body: the worker must treat it as transient and
        // return retry, keeping the partial file for a Range resume.
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                MockResponse()
                    .setBody("0123456789")
                    .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        }

        val id = enqueueChapter("c1", server.url("/audio/c1.mp3").toString())
        val retried = awaitRetried(id)
        assertEquals(WorkInfo.State.ENQUEUED, retried.state)
        assertEquals("the retry is the second run", 1, retried.runAttemptCount)

        runBlocking {
            assertTrue("the chapter is not marked downloaded on a failed attempt", !chapterDao.getChapter("c1")!!.isDownloaded)
        }
        assertTrue("the partial file is kept for the Range resume", target.exists())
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
