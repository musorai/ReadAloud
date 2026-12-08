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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import java.io.File

/**
 * The F1.6 delete contract (review remediation plan, finding A29, review
 * round 2): deleting a download cancels the book's work, removes the whole
 * downloads directory INCLUDING files orphaned by the C1 bug, clears the
 * download flags but KEEPS the chapter rows (cached metadata backs Continue
 * Listening and offline details), and keeps the book row and its bookmark.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class DownloadRepositoryImplTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @Inject
    lateinit var database: ReadAloudDatabase

    private lateinit var server: MockWebServer
    private lateinit var repository: DownloadRepositoryImpl

    private val bookId = "db1"
    private val source = BookSource.LIBRIVOX

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
        FakeHolder.reset()
        server = MockWebServer()
        server.start()
        repository = DownloadRepositoryImpl(
            database.chapterDao(),
            database.bookDao(),
            FakeHolder.settingsRepository,
            context,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun bookDir(): File = File(File(context.filesDir, "downloads"), "${source.name}/$bookId")

    private fun seedBookAndChapters() = runBlocking {
        database.bookDao().cacheMetadata(
            BookEntity(
                id = bookId, source = source.name, title = "Book", author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = null,
                isBookmarked = true,
            ),
        )
        val chapters = listOf(
            ChapterEntity(
                id = "c1", bookId = bookId, bookSource = source.name, position = 1,
                title = "Chapter One", audioUrl = "https://stored.example/c1.mp3", durationMs = 1000L,
            ),
            ChapterEntity(
                id = "c2", bookId = bookId, bookSource = source.name, position = 2,
                title = "Chapter Two", audioUrl = "https://stored.example/c2.mp3", durationMs = 1000L,
            ),
        )
        database.chapterDao().cacheChapters(bookId, source.name, chapters)
        // c1 downloaded, with a real file behind it.
        val file = File(bookDir(), "c1.mp3")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(32) { 1 })
        database.chapterDao().updateDownloadStatus("c1", true, file.absolutePath, 777L)
        // An orphan file with NO chapter row (the C1 leftovers deleteDownload exists for).
        File(bookDir(), "orphan.mp3").writeBytes(ByteArray(8) { 2 })
    }

    @Test
    fun deleteDownloadClearsFilesAndFlagsButKeepsRowsBookAndBookmark() = runBlocking {
        seedBookAndChapters()

        repository.deleteDownload(bookId, source)

        assertFalse("the book directory (orphan files included) is gone", bookDir().exists())

        val rows = database.chapterDao().getChapters(bookId, source.name)
        assertEquals("the chapter rows survive", setOf("c1", "c2"), rows.map { it.id }.toSet())
        assertTrue(
            "the download flags are cleared, the metadata kept",
            rows.all { !it.isDownloaded && it.localPath == null && it.downloadedAt == null && it.title.isNotBlank() },
        )

        val book = database.bookDao().getById(bookId, source.name)!!
        assertTrue("the book row and its bookmark survive", book.isBookmarked)

        // Whatever was queued or running under the book's tag is finished.
        val infos = WorkManager.getInstance(context)
            .getWorkInfosByTag(ChapterDownloadWorker.bookTag(bookId)).get()
        assertTrue(infos.all { it.state.isFinished })
    }

    @Test
    fun deleteDownloadCancelsQueuedWorkUnderTheBookTag() = runBlocking {
        seedBookAndChapters()
        // A queued chapter download (its server answer is a deterministic
        // client error, so the worker finishes fast on its own); after the
        // delete, nothing under the tag may remain active.
        val doomed = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookId,
                    ChapterDownloadWorker.KEY_SOURCE to source.name,
                    ChapterDownloadWorker.KEY_CHAPTER_ID to "c2",
                    ChapterDownloadWorker.KEY_AUDIO_URL to server.url("/audio/c2.mp3").toString(),
                ),
            )
            .addTag(ChapterDownloadWorker.bookTag(bookId))
            .build()
        server.enqueue(MockResponse().setResponseCode(404))
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName(bookId, "c2"),
            ExistingWorkPolicy.KEEP,
            doomed,
        )

        repository.deleteDownload(bookId, source)

        val infos = workManager.getWorkInfosByTag(ChapterDownloadWorker.bookTag(bookId)).get()
        assertTrue("work exists under the book tag", infos.isNotEmpty())
        assertTrue(
            "every work item under the tag is finished: ${infos.map { it.state }}",
            infos.all { it.state.isFinished },
        )
        assertFalse(bookDir().exists())
        val row = database.chapterDao().getChapter("c2")!!
        assertTrue(!row.isDownloaded)
        assertTrue("chapter rows are kept", database.chapterDao().getChapters(bookId, source.name).size == 2)
    }
}
