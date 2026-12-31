// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import android.content.Context
import androidx.datastore.preferences.core.stringPreferencesKey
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
import java.io.File
import java.util.UUID
import kotlin.math.min
import java.util.concurrent.atomic.AtomicInteger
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.data.remote.youtube.YouTubeAudioVariant
import org.readaloud.app.data.remote.youtube.YouTubeExtractorGateway
import org.readaloud.app.data.remote.youtube.YouTubeHttpClient
import org.readaloud.app.data.remote.youtube.YouTubeLinks
import org.readaloud.app.data.remote.youtube.YouTubeStreamResolver
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.domain.model.ServerCopy
import org.readaloud.app.domain.repository.ServerCopyRepository
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import org.readaloud.app.testing.YoutubeTestClientHolder

/**
 * Real `ChapterDownloadWorker` and `AbsCopyWorker` driven through WorkManager
 * against the REAL YouTube link interceptor + resolver. Only the outer NPE
 * gateway is faked to return MockWebServer audio URLs — zero live network.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class YoutubeDownloadAndCopyWorkerTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @Inject lateinit var database: ReadAloudDatabase
    @Inject lateinit var copyBackoff: CopyBackoff
    @Inject lateinit var serverCopyRepository: ServerCopyRepository

    private lateinit var server: MockWebServer
    private lateinit var workManager: WorkManager
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val ytBookId = "ytv_u1LVuksdknk"
    private val copyKey = "${BookSource.YOUTUBE.name}:$ytBookId"
    private val mediaBytes = ByteArray(64_000) { (it % 251).toByte() }
    private val audioHits = AtomicInteger(0)
    private val absUploadRequests = AtomicInteger(0)
    private val absChapterPosts = AtomicInteger(0)
    private val uploadBodies = mutableListOf<ByteArray>()
    private val chapterBodies = mutableListOf<ByteArray>()
    @Volatile private var searchHasItem = false

    private class YoutubeFakeGateway(private val serverUrl: String) : YouTubeExtractorGateway {
        override fun videoInfo(videoId: String) = org.readaloud.app.data.remote.youtube.YouTubeVideoInfo(
            id = videoId, title = "YT test", uploaderName = "Chan", description = null,
            durationSec = 3600, viewCount = 0, isVod = true, isShortForm = false, segments = emptyList(),
            audioStreams = listOf(YouTubeAudioVariant(140, true, 128, true, serverUrl, -1L)),
        )
        override fun search(query: String) = throw UnsupportedOperationException()
        override fun searchNext(query: String, continuationHandle: Any) = throw UnsupportedOperationException()
        override fun playlistPage(playlistUrl: String) = throw UnsupportedOperationException()
        override fun playlistNextPage(playlistUrl: String, continuationHandle: Any) = throw UnsupportedOperationException()
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: return MockResponse().setResponseCode(404)
                return when {
                    path.startsWith("/m4a/") -> {
                        val range = request.getHeader("Range") ?: return MockResponse().setResponseCode(400)
                        val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                        val end = minOf(range.substringAfter('-').toIntOrNull() ?: (mediaBytes.size - 1), mediaBytes.size - 1)
                        val slice = mediaBytes.copyOfRange(start, end + 1)
                        audioHits.incrementAndGet()
                        MockResponse().setResponseCode(206)
                            .setHeader("Content-Type", "audio/mp4")
                            .setHeader("Content-Range", "bytes $start-$end/${mediaBytes.size}")
                            .setHeader("Content-Length", slice.size.toString())
                            .setBody(Buffer().write(slice))
                    }
                    path.startsWith("/login") -> MockResponse().setResponseCode(200).setBody("""{"user":{"token":"test-token"}}""")
                    path.contains("/search?q=") -> {
                        val item = if (searchHasItem) {
                            """{"libraryItem":{"id":"server-item-1","media":{"metadata":{"title":"YT Copy Book","authorName":"Chan"}}}}"""
                        } else ""
                        MockResponse().setResponseCode(200).setBody("""{"book":[$item]}""")
                    }
                    path.startsWith("/api/upload") -> {
                        absUploadRequests.incrementAndGet()
                        searchHasItem = true // server scan finds the uploaded item
                        uploadBodies.add(request.body?.readByteArray() ?: ByteArray(0))
                        MockResponse().setResponseCode(200).setBody("OK")
                    }
                    path.contains("/chapters") -> {
                        absChapterPosts.incrementAndGet()
                        chapterBodies.add(request.body?.readByteArray() ?: ByteArray(0))
                        MockResponse().setResponseCode(200).setBody("""{"success":true,"updated":true}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        hiltRule.inject()
        FakeHolder.reset()
        YoutubeTestClientHolder.client = YouTubeHttpClient(YouTubeStreamResolver(YoutubeFakeGateway(server.url("/m4a/fake-audio.m4a").toString())))
        copyBackoff.scanAttempts = 3
        copyBackoff.scanBaseMs = 1L
        copyBackoff.chaptersAttempts = 3
        copyBackoff.chaptersBaseMs = 1L
        workManager = WorkManager.getInstance(context)

        runBlocking {
            FakeHolder.settingsRepository.state.value = AppSettings(
                absUrl = server.url("/").toString(),
                absLibraryId = "lib1",
                absFolderId = "folder1",
                absWifiOnly = false,
                youtubeCopyToServerEnabled = false,
            )
            FakeHolder.settingsDataStore.updateData {
                it.toMutablePreferences().apply {
                    this[stringPreferencesKey("abs_url")] = server.url("/").toString()
                }
            }
            database.bookDao().cacheMetadata(
                BookEntity(
                    id = ytBookId, source = BookSource.YOUTUBE.name, title = "YT Copy Book", author = "Chan",
                    genre = null, description = null, coverUrl = null, durationMs = 3_600_000L,
                ),
            )
        }
        cleanDirs()
    }

    @After
    fun tearDown() {
        YoutubeTestClientHolder.client = null
        cleanDirs()
        server.shutdown()
    }

    private fun cleanDirs() {
        File(context.filesDir, "downloads/YOUTUBE/$ytBookId").deleteRecursively()
        File(context.filesDir, "copy-staging/$copyKey").deleteRecursively()
    }

    private suspend fun seedChapter(id: String, position: Int, audioUrl: String, localFile: File? = null, durationMs: Long = 30_000, startOffsetMs: Long = 0) {
        database.chapterDao().insertOrIgnore(
            ChapterEntity(
                id = id, bookId = ytBookId, bookSource = BookSource.YOUTUBE.name,
                position = position, title = "Chapter $position", audioUrl = audioUrl,
                durationMs = durationMs, startOffsetMs = startOffsetMs,
            ),
        )
        if (localFile != null) {
            localFile.parentFile!!.mkdirs()
            localFile.writeBytes(mediaBytes)
            database.chapterDao().updateDownloadStatus(id, ytBookId, BookSource.YOUTUBE.name, true, localFile.absolutePath, System.currentTimeMillis())
        }
    }

    private fun enqueueDownloadUnit(unitKey: String) {
        val req = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to ytBookId,
                    ChapterDownloadWorker.KEY_SOURCE to BookSource.YOUTUBE.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to unitKey,
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .build()
        val id = req.id
        workManager.enqueueUniqueWork(ChapterDownloadWorker.workName(ytBookId, BookSource.YOUTUBE.name, unitKey), ExistingWorkPolicy.REPLACE, req)
        WorkManagerTestInitHelper.getTestDriver(context)?.setAllConstraintsMet(id)
        awaitFinished(id)
    }

    private fun enqueueCopy(): WorkInfo.State {
        // Snapshot the settings seeded in setUp for the immutable destination.
        val settings = FakeHolder.settingsRepository.state.value
        val dest = AbsCopyDestination(settings.absUrl, settings.absLibraryId, settings.absFolderId)
        AbsCopyWorker.enqueue(
            context, copyKey, ytBookId, BookSource.YOUTUBE.name, "YT Copy Book", "Chan",
            keepLocal = true, wifiOnly = false, destination = dest, replace = true,
        )
        val uniqueName = AbsCopyWorker.workName(copyKey, AbsCopyWorker.destinationScopeKey(dest))
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline) {
            val infos = workManager.getWorkInfosForUniqueWork(uniqueName).get()
            val info = infos.firstOrNull { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED || it.state.isFinished }
            val target = info ?: infos.firstOrNull()
            if (target != null) {
                if (!target.state.isFinished) {
                    WorkManagerTestInitHelper.getTestDriver(context)?.setAllConstraintsMet(target.id)
                } else {
                    return target.state
                }
            }
            Thread.sleep(25)
        }
        throw AssertionError("copy work did not finish")
    }

    private fun awaitFinished(id: UUID) {
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline) {
            val info = workManager.getWorkInfoById(id).get()
            if (info != null) {
                if (!info.state.isFinished) {
                    WorkManagerTestInitHelper.getTestDriver(context)?.setAllConstraintsMet(info.id)
                } else {
                    assertEquals("work failed with output ${info.outputData}", WorkInfo.State.SUCCEEDED, info.state)
                    return
                }
            }
            Thread.sleep(25)
        }
        throw AssertionError("download unit work $id did not finish")
    }

    @Test
    fun sharedVideoTimestampChaptersDownloadOnceToM4aAndShareLocalPath() = runBlocking {
        val sharedUrl = YouTubeLinks.linkUrl("u1LVuksdknk", 140)
        seedChapter("$ytBookId:0", 1, sharedUrl, startOffsetMs = 0)
        seedChapter("$ytBookId:30", 2, sharedUrl, startOffsetMs = 30_000)

        val unitKey = minOf("$ytBookId:0", "$ytBookId:30")
        enqueueDownloadUnit(unitKey)

        assertEquals("shared-file unit must download ONE audio body, not one per chapter", 1, audioHits.get())
        val expectedFile = File(File(File(context.filesDir, "downloads/YOUTUBE"), ytBookId), "$unitKey.m4a")
        assertTrue("expected .m4a file at $expectedFile", expectedFile.exists())
        assertEquals(mediaBytes.size.toLong(), expectedFile.length())

        val rows = database.chapterDao().getVisibleChapters(ytBookId, BookSource.YOUTUBE.name)
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.localPath == expectedFile.absolutePath })
    }

    @Test
    fun absCopyRefusedWhenOptInOffAndWorkerSendsNoUpload() = runBlocking {
        val f = File(File(context.filesDir, "downloads/YOUTUBE"), "$ytBookId/local.m4a")
        seedChapter("$ytBookId:0", 1, YouTubeLinks.linkUrl("u1LVuksdknk", 140), localFile = f)

        val state = enqueueCopy()
        assertEquals(WorkInfo.State.FAILED, state)
        assertEquals("zero ABS upload requests when opt-in setting is false", 0, absUploadRequests.get())
        assertEquals(0, absChapterPosts.get())
        assertEquals(CopyStatus.FAILED, serverCopyRepository.get(copyKey)?.status)
    }

    @Test
    fun absCopyAllowedByOptInStagesLinkUrlAsM4aAndPostsSharedFileChapterMarks() = runBlocking {
        // Remote (non-downloaded) YouTube chapters: forces staging via youtubeHttpClient.mediaClient.
        val sharedUrl = YouTubeLinks.linkUrl("u1LVuksdknk", 140)
        seedChapter("$ytBookId:0", 1, sharedUrl, startOffsetMs = 0)
        seedChapter("$ytBookId:30", 2, sharedUrl, startOffsetMs = 30_000)

        FakeHolder.settingsRepository.state.value =
            FakeHolder.settingsRepository.state.value.copy(youtubeCopyToServerEnabled = true)

        val state = enqueueCopy()
        assertEquals(WorkInfo.State.SUCCEEDED, state)
        assertEquals(1, absUploadRequests.get())
        assertEquals(CopyStatus.COPIED, serverCopyRepository.get(copyKey)?.status)

        val bodyLatin1 = String(uploadBodies.first(), Charsets.ISO_8859_1)
        assertTrue("uploaded filename must end in .m4a, body had: ${Regex("filename=\"[^\"]+\"").find(bodyLatin1)?.value}",
            Regex("filename=\"[^\"]+\\.m4a\"").containsMatchIn(bodyLatin1))
        assertFalse(Regex("filename=\"[^\"]+\\.mp3\"").containsMatchIn(bodyLatin1))
        assertTrue("shared single-file YouTube chapters post offset marks after scan", absChapterPosts.get() >= 1)
        assertTrue("chapters list body had start offsets", chapterBodies.any { String(it, Charsets.UTF_8).contains("\"start\"") })
    }

    @Test
    fun markerRowPollsOnlyEvenWhenOptInTurnedOff() = runBlocking {
        val f = File(File(context.filesDir, "downloads/YOUTUBE"), "$ytBookId/local.m4a")
        seedChapter("$ytBookId:0", 1, YouTubeLinks.linkUrl("u1LVuksdknk", 140), localFile = f)
        serverCopyRepository.upsert(
            ServerCopy(copyKey, status = CopyStatus.UPLOAD_SENT, bookId = ytBookId, source = BookSource.YOUTUBE.name, title = "YT Copy Book", author = "Chan"),
        )
        searchHasItem = true // server already has the uploaded item -> poll finds it

        val state = enqueueCopy()
        assertEquals(WorkInfo.State.SUCCEEDED, state)
        assertEquals("poll-only marker row must never re-upload even with opt-in off", 0, absUploadRequests.get())
        assertEquals(CopyStatus.COPIED, serverCopyRepository.get(copyKey)?.status)
    }
}
