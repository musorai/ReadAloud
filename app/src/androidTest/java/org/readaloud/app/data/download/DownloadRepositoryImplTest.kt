// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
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
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.service.PlaybackSessionHolder
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import org.readaloud.app.util.catching
import java.io.File

/**
 * The F1.6 delete contract (review remediation plan, finding A29, review
 * round 2) and the F4.4/F4.5 additions (findings H15/A13): deleting a download
 * cancels the book's work under BOTH tags, clears rows and files under the
 * per-book lock the worker's finalize section shares (M3), removes the whole
 * downloads directory INCLUDING files orphaned by the C1 bug, clears the
 * download flags but KEEPS the chapter rows (cached metadata backs Continue
 * Listening and offline details), and keeps the book row and its bookmark.
 * Eviction skips pinned, session-held, active-work and trigger books, orders
 * by last-played then downloaded, and accounts DISTINCT paths (an akniga
 * book's shared file counts once, finding C4).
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

    @Inject
    lateinit var copyBackoff: org.readaloud.app.data.download.CopyBackoff

    private lateinit var server: MockWebServer
    private lateinit var repository: DownloadRepositoryImpl
    private lateinit var sessionHolder: PlaybackSessionHolder
    /** The SAME lock instance the repository holds (the escape test shares it). */
    private lateinit var downloadLocks: DownloadLocks

    private val bookId = "db1"
    private val source = BookSource.LIBRIVOX

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** Book directories THIS class creates (minor 5). */
    private val ownBookIds = listOf(
        "db1", "db2", "pinned", "oldest", "held", "other", "active", "trigger",
        "huge", "played-new", "played-old", "never-played", "single",
    )

    private fun cleanOwnBookDirs() {
        ownBookIds.forEach { id -> File(context.filesDir, "downloads/${source.name}/$id").deleteRecursively() }
        File(context.filesDir, "downloads/AKNINGA/akniga").deleteRecursively()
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
        sessionHolder = PlaybackSessionHolder()
        downloadLocks = DownloadLocks()
        val litres = org.readaloud.app.testing.DormantLitresStack.over(database)
        repository = DownloadRepositoryImpl(
            database.chapterDao(),
            database.bookDao(),
            FakeHolder.settingsRepository,
            sessionHolder,
            downloadLocks,
            org.readaloud.app.testing.FakePlaybackRepository(),
            litres.bookRepository,
            litres.sessionBootstrap,
            org.readaloud.app.testing.DormantYoutubeStack.over(database),
            context,
        )
        cleanOwnBookDirs()
    }

    @After
    fun tearDown() {
        server.shutdown()
        cleanOwnBookDirs()
    }

    private fun bookDir(sourceName: String = source.name, bookIdValue: String = bookId): File =
        File(File(context.filesDir, "downloads"), "$sourceName/$bookIdValue")

    private fun bytesResponse(body: ByteArray): MockResponse =
        MockResponse().setResponseCode(200).setBody(okio.Buffer().write(body))

    private fun seedBookAndChapters(sourceName: String = source.name, bookIdValue: String = bookId) = runBlocking {
        database.bookDao().cacheMetadata(
            BookEntity(
                id = bookIdValue, source = sourceName, title = "Book", author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = null,
                isBookmarked = true,
            ),
        )
        val chapters = listOf(
            ChapterEntity(
                id = "c1", bookId = bookIdValue, bookSource = sourceName, position = 1,
                title = "Chapter One", audioUrl = "https://stored.example/c1.mp3", durationMs = 1000L,
            ),
            ChapterEntity(
                id = "c2", bookId = bookIdValue, bookSource = sourceName, position = 2,
                title = "Chapter Two", audioUrl = "https://stored.example/c2.mp3", durationMs = 1000L,
            ),
        )
        database.chapterDao().cacheChapters(bookIdValue, sourceName, chapters)
        // c1 downloaded, with a real file behind it.
        val file = File(bookDir(sourceName, bookIdValue), "c1.mp3")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(32) { 1 })
        database.chapterDao().updateDownloadStatus("c1", bookIdValue, sourceName, true, file.absolutePath, 777L)
        // An orphan file with NO chapter row (the C1 leftovers deleteDownload exists for).
        File(bookDir(sourceName, bookIdValue), "orphan.mp3").writeBytes(ByteArray(8) { 2 })
    }

    @Test
    fun deleteDownloadClearsFilesAndFlagsButKeepsRowsBookAndBookmark() = runBlocking {
        seedBookAndChapters()

        repository.deleteDownload(bookId, source)

        assertFalse("the chapter-row-referenced audio file is deleted", File(bookDir(), "c1.mp3").exists())
        assertTrue(
            "only the pre-existing orphan survives; chapter audio and .part files are gone and nothing was recreated: ${bookDir().listFiles()?.map { it.name }}",
            bookDir().isDirectory && bookDir().listFiles()?.map { it.name }?.toSet() == setOf("orphan.mp3"),
        )

        val rows = database.chapterDao().getChapters(bookId, source.name)
        assertEquals("the chapter rows survive", setOf("c1", "c2"), rows.map { it.id }.toSet())
        assertTrue(
            "the download flags are cleared, the metadata kept",
            rows.all { !it.isDownloaded && it.localPath == null && it.downloadedAt == null && it.title.isNotBlank() },
        )

        val book = database.bookDao().getById(bookId, source.name)!!
        assertTrue("the book row and its bookmark survive", book.isBookmarked)

        // Whatever was queued or running under the book's tags is finished.
        val infos = WorkManager.getInstance(context)
            .getWorkInfosByTag(ChapterDownloadWorker.bookTag(bookId, source.name)).get()
        assertTrue(infos.all { it.state.isFinished })
    }

    @Test
    fun deleteDownloadCancelsQueuedWorkUnderTheBookTag() = runBlocking {
        seedBookAndChapters()
        // A QUEUED chapter download: the CONNECTED constraint keeps it from
        // running in the test, so cancel (not a fast worker exit) is what
        // finishes it; after the delete, nothing under the tag may remain
        // active.
        val doomed = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookId,
                    ChapterDownloadWorker.KEY_SOURCE to source.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to "c2",
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build(),
            )
            .addTag(ChapterDownloadWorker.bookTag(bookId, source.name))
            .build()
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName(bookId, source.name, "c2"),
            ExistingWorkPolicy.KEEP,
            doomed,
        )

        repository.deleteDownload(bookId, source)

        // Cancel + prune (minor 3) remove the work records entirely; whatever
        // remains under the tag must be finished either way.
        listOf(
            ChapterDownloadWorker.workTag(bookId, source.name),
            ChapterDownloadWorker.bookTag(bookId, source.name),
        ).forEach { tag ->
            val infos = workManager.getWorkInfosByTag(tag).get()
            assertTrue(
                "no active work survives the delete under $tag: ${infos.map { it.state }}",
                infos.none { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING },
            )
        }
        assertTrue(
            "only the pre-existing orphan survives; chapter audio and .part files are gone and nothing was recreated: ${bookDir().listFiles()?.map { it.name }}",
            bookDir().isDirectory && bookDir().listFiles()?.map { it.name }?.toSet() == setOf("orphan.mp3"),
        )
        val row = database.chapterDao().getChapter("c2", bookId, source.name)!!
        assertTrue(!row.isDownloaded)
        assertTrue("chapter rows are kept", database.chapterDao().getChapters(bookId, source.name).size == 2)
    }

    @Test
    fun deleteDownloadCancelsWorkUnderBothTags() = runBlocking {
        seedBookAndChapters()
        // The source-scoped tags carry new work; a legacy `book:<id>`-only tag
        // carries pre-upgrade items. Legacy items are cancelled per-id ONLY
        // when their inputData source matches THIS source — another source's
        // legacy job with the same bookId must survive untouched.
        val unmetConnected = androidx.work.Constraints.Builder()
            .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()
        val doomed = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookId,
                    ChapterDownloadWorker.KEY_SOURCE to source.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to "c2",
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .setConstraints(unmetConnected)
            .addTag(ChapterDownloadWorker.workTag(bookId, source.name))
            .addTag(ChapterDownloadWorker.bookTag(bookId, source.name))
            .build()
        val legacyOurs = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookId,
                    ChapterDownloadWorker.KEY_SOURCE to source.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to "c1",
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .setConstraints(unmetConnected)
            .addTag(ChapterDownloadWorker.workTag(bookId, source.name))
            .addTag(ChapterDownloadWorker.legacyBookTag(bookId))
            .build()
        val legacyOtherSource = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookId,
                    ChapterDownloadWorker.KEY_SOURCE to BookSource.AKNINGA.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to "x",
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .setConstraints(unmetConnected)
            .addTag(ChapterDownloadWorker.workTag(bookId, BookSource.AKNINGA.name))
            .addTag(ChapterDownloadWorker.legacyBookTag(bookId))
            .build()
        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName(bookId, source.name, "c2"),
            ExistingWorkPolicy.KEEP,
            doomed,
        )
        workManager.enqueue(legacyOurs)
        workManager.enqueue(legacyOtherSource)

        try {
            repository.cancelBook(bookId, source)

            (listOf(ChapterDownloadWorker.workTag(bookId, source.name)) +
                listOf(ChapterDownloadWorker.bookTag(bookId, source.name))).forEach { tag ->
                val infos = workManager.getWorkInfosByTag(tag).get()
                assertTrue(
                    "no active work survives the cancel under $tag: ${infos.map { it.state }}",
                    infos.none { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING },
                )
            }
            assertEquals(
                "legacy job of THIS source is cancelled by id",
                WorkInfo.State.CANCELLED,
                workManager.getWorkInfoById(legacyOurs.id).get()!!.state,
            )
            assertEquals(
                "another source's legacy job with the same bookId is NEVER cancelled",
                WorkInfo.State.ENQUEUED,
                workManager.getWorkInfoById(legacyOtherSource.id).get()!!.state,
            )
        } finally {
            workManager.cancelWorkById(legacyOtherSource.id)
        }
    }

    // --- M3: the delete vs. mid-write worker race ---

    /** Polls until the work [id] reports RUNNING. */
    private fun awaitRunning(id: java.util.UUID) {
        val workManager = WorkManager.getInstance(context)
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val info = workManager.getWorkInfoById(id).get()
            if (info != null && info.state == WorkInfo.State.RUNNING) return
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("work $id never started; last ${info?.state}")
            }
            Thread.sleep(20)
        }
    }

    /** Polls until no worker is RUNNING (a stopped worker may still be writing). */
    private fun awaitNoRunningWork() {
        val workManager = WorkManager.getInstance(context)
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val running = workManager.getWorkInfos(
                androidx.work.WorkQuery.Builder.fromStates(listOf(WorkInfo.State.RUNNING)).build(),
            ).get()
            if (running.isEmpty()) return
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("a worker is still RUNNING: ${running.map { it.id }}")
            }
            Thread.sleep(20)
        }
    }

    @Test
    fun deleteWhileAUnitIsStreamingLeavesNothingBehind() = runBlocking {
        seedBookAndChapters()
        // The doomed unit streams from MockWebServer (the seeded rows carry
        // fake URLs, so point c2 at the server): the delete lands while the
        // worker is mid-body. The per-book lock (M3) plus the
        // cancel-before-lock order must leave NO row marked and NO file
        // behind.
        database.chapterDao().updateAudioUrl(
            "c2", bookId, source.name, server.url("/audio/c2.mp3").toString(), System.currentTimeMillis(),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                // 16 KB throttled to 512 bytes per 100 ms: the delete lands
                // well inside the streaming.
                .setBody(String(CharArray(16 * 1024) { 'a' }))
                .throttleBody(512, 100, java.util.concurrent.TimeUnit.MILLISECONDS),
        )
        val workManager = WorkManager.getInstance(context)
        val streaming = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookId,
                    ChapterDownloadWorker.KEY_SOURCE to source.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to "c2",
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build(),
            )
            .addTag(ChapterDownloadWorker.workTag(bookId, source.name))
            .addTag(ChapterDownloadWorker.bookTag(bookId, source.name))
            .build()
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName(bookId, source.name, "c2"),
            ExistingWorkPolicy.KEEP,
            streaming,
        )
        WorkManagerTestInitHelper.getTestDriver(context)?.setAllConstraintsMet(streaming.id)
        awaitRunning(streaming.id)

        repository.deleteDownload(bookId, source)

        // Let the stopped worker reach (and decline) its finalize section.
        awaitNoRunningWork()

        val rows = database.chapterDao().getChapters(bookId, source.name)
        assertTrue(
            "no row was marked back after the delete: ${rows.filter { it.isDownloaded }}",
            rows.none { it.isDownloaded },
        )
        assertTrue(
            "only the pre-existing orphan survives; chapter audio and .part files are gone and nothing was recreated: ${bookDir().listFiles()?.map { it.name }}",
            bookDir().isDirectory && bookDir().listFiles()?.map { it.name }?.toSet() == setOf("orphan.mp3"),
        )
    }

    /** Polls until no ENQUEUED or RUNNING work remains under the book's tags. */
    private suspend fun awaitNoActiveWork(bookId: String, source: BookSource) {
        val workManager = WorkManager.getInstance(context)
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val active = catching {
                (workManager.getWorkInfosByTag(ChapterDownloadWorker.workTag(bookId, source.name)).get() +
                    workManager.getWorkInfosByTag(ChapterDownloadWorker.bookTag(bookId, source.name)).get())
                    .any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
            }.getOrDefault(true)
            if (!active) return
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("work for $bookId never settled")
            }
            delay(20)
        }
    }

    // --- Major-1 (review on 2fe45e0): the chain enqueue cannot escape a delete ---

    @Test
    fun aChainMemberPostedAfterTheFirstCancelIsRemovedByTheDelete() = runBlocking {
        seedBookAndChapters()
        database.chapterDao().updateAudioUrl(
            "c2", bookId, source.name, server.url("/audio/c2.mp3").toString(), System.currentTimeMillis(),
        )
        val workManager = WorkManager.getInstance(context)
        val bookLock = downloadLocks.forBook(bookId, source.name)

        // A marker under the book's tags, constrained so it never runs: its
        // CANCELLED state is the deterministic signal that the delete's FIRST
        // cancel (outside the lock) has completed.
        val marker = OneTimeWorkRequestBuilder<DownloadPruneWorker>()
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build(),
            )
            .addTag(ChapterDownloadWorker.bookTag(bookId, source.name))
            .build()
        workManager.enqueue(marker)

        // Hold the book lock, THEN run the delete: its first cancel completes
        // (the marker flips to CANCELLED) and it blocks on the held lock.
        val lockAcquired = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseLock = kotlinx.coroutines.CompletableDeferred<Unit>()
        val lockJob = launch {
            bookLock.withLock {
                lockAcquired.complete(Unit)
                releaseLock.await()
            }
        }
        lockAcquired.await()
        val deleteJob = launch { repository.deleteDownload(bookId, source) }
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val cancelled = catching {
                workManager.getWorkInfoById(marker.id).get()?.state == WorkInfo.State.CANCELLED
            }.getOrDefault(false)
            if (cancelled) break
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("the delete's first cancel never completed")
            }
            delay(20)
        }

        // The escape, inside the gated window: the chain member is posted
        // AFTER the first cancel completed, while the deleter still waits on
        // the lock - only the SECOND cancel (inside the lock) can remove it.
        ChapterDownloadWorker.enqueueUnit(context, bookId, source.name, "c2", chain = true)
        awaitTagHasEnqueuedWork(workManager, bookId, source.name)

        // The deleter proceeds: its in-lock cancel must reach the member.
        releaseLock.complete(Unit)
        lockJob.join()
        deleteJob.join()
        awaitNoActiveWork(bookId, source)

        val rows = database.chapterDao().getChapters(bookId, source.name)
        assertTrue("no row is flagged after the delete: ${rows.filter { it.isDownloaded }}", rows.none { it.isDownloaded })
        assertTrue(
            "only the pre-existing orphan survives; chapter audio and .part files are gone and nothing was recreated: ${bookDir().listFiles()?.map { it.name }}",
            bookDir().isDirectory && bookDir().listFiles()?.map { it.name }?.toSet() == setOf("orphan.mp3"),
        )
    }

    /** Polls until some work under the book's source tag is ENQUEUED. */
    private suspend fun awaitTagHasEnqueuedWork(
        workManager: WorkManager,
        bookId: String,
        sourceName: String,
    ) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val enqueued = catching {
                workManager.getWorkInfosByTag(ChapterDownloadWorker.workTag(bookId, sourceName)).get()
                    .any { it.state == WorkInfo.State.ENQUEUED }
            }.getOrDefault(false)
            if (enqueued) return
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("the escaped chain member never appeared under the tag")
            }
            delay(20)
        }
    }

    // --- minor 1 (review on 2fe45e0): the prune is scoped to ONE book ---

    @Test
    fun cancellingOneBookKeepsTheOtherBooksFailedRow() = runBlocking {
        seedBookAndChapters()
        val bookB = "db2"
        database.bookDao().cacheMetadata(
            BookEntity(
                id = bookB, source = source.name, title = "Book B", author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = null,
            ),
        )
        database.chapterDao().cacheChapters(
            bookB, source.name,
            listOf(
                ChapterEntity(
                    id = "b-c1", bookId = bookB, bookSource = source.name, position = 1,
                    title = "Chapter One", audioUrl = server.url("/audio/b-c1.mp3").toString(),
                    durationMs = 1000L,
                ),
            ),
        )
        // Both books' units fail deterministically against the server.
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404))
        // The seeded rows carry fake URLs: point the doomed units at the
        // server so a fetch never leaves the test (a real-network answer to
        // the fake URL would make the unit succeed or retry nondeterministically).
        database.chapterDao().updateAudioUrl(
            "c2", bookId, source.name, server.url("/audio/c2.mp3").toString(), System.currentTimeMillis(),
        )
        val workManager = WorkManager.getInstance(context)
        val doomedA = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookId,
                    ChapterDownloadWorker.KEY_SOURCE to source.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to "c2",
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .addTag(ChapterDownloadWorker.WORK_TAG_ROOT)
            .addTag(ChapterDownloadWorker.workTag(bookId, source.name))
            .addTag(ChapterDownloadWorker.bookTag(bookId, source.name))
            .build()
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName(bookId, source.name, "c2"),
            ExistingWorkPolicy.KEEP,
            doomedA,
        )
        database.chapterDao().updateAudioUrl(
            "b-c1", bookB, source.name, server.url("/audio/b-c1.mp3").toString(), System.currentTimeMillis(),
        )
        val doomedB = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookB,
                    ChapterDownloadWorker.KEY_SOURCE to source.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to "b-c1",
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .addTag(ChapterDownloadWorker.WORK_TAG_ROOT)
            .addTag(ChapterDownloadWorker.workTag(bookB, source.name))
            .addTag(ChapterDownloadWorker.bookTag(bookB, source.name))
            .build()
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName(bookB, source.name, "b-c1"),
            ExistingWorkPolicy.KEEP,
            doomedB,
        )
        awaitFailed(workManager, doomedA.id)
        awaitFailed(workManager, doomedB.id)
        val before = repository.observeActiveDownloadWork().first()
        assertTrue("both failures are visible", before.count { it.failed } == 2)

        repository.cancelBook(bookId, source)

        val after = repository.observeActiveDownloadWork().first()
        assertTrue(
            "book A's cancelled failure is pruned: $after",
            after.none { it.bookId == bookId },
        )
        assertTrue(
            "book B's failure and its Retry survive: $after",
            after.any { it.bookId == bookB && it.failed && it.failedUnitKey == "b-c1" },
        )
    }

    /** Polls until the work [id] reports FAILED. */
    private suspend fun awaitFailed(workManager: WorkManager, id: java.util.UUID) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val info = workManager.getWorkInfoById(id).get()
            if (info != null && info.state == WorkInfo.State.FAILED) return
            if (info != null && info.state.isFinished) {
                throw AssertionError("the unit finished as ${info.state}; FAILED was expected")
            }
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("the unit never failed; last ${info?.state}")
            }
            delay(20)
        }
    }

    // --- minor 2 (review on 2fe45e0): the retry carries the failure's chain shape ---

    @Test
    fun retryUnitPassesTheChainFlagThroughBothWays() = runBlocking {
        // Two books, two units each (distinct URLs). The retry's chain flag
        // is observable by its EFFECT: chain = true chains into the next
        // unit, chain = false stays single (WorkInfo carries no input data).
        seedBookAndChapters()
        val bookB = "db2"
        database.bookDao().cacheMetadata(
            BookEntity(
                id = bookB, source = source.name, title = "Book B", author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = null,
            ),
        )
        val rowsB = listOf(
            ChapterEntity(
                id = "b-1", bookId = bookB, bookSource = source.name, position = 1,
                title = "B One", audioUrl = server.url("/audio/b-1.mp3").toString(), durationMs = 1000L,
            ),
            ChapterEntity(
                id = "b-2", bookId = bookB, bookSource = source.name, position = 2,
                title = "B Two", audioUrl = server.url("/audio/b-2.mp3").toString(), durationMs = 1000L,
            ),
        )
        database.chapterDao().cacheChapters(bookB, source.name, rowsB)
        database.chapterDao().updateAudioUrl("c1", bookId, source.name, server.url("/audio/c1.mp3").toString(), System.currentTimeMillis())
        database.chapterDao().updateAudioUrl("c2", bookId, source.name, server.url("/audio/c2.mp3").toString(), System.currentTimeMillis())

        // Book A retried as a chain: c1 succeeds, the chained c2 unit runs.
        server.enqueue(bytesResponse(ByteArray(10) { 1 }))
        server.enqueue(bytesResponse(ByteArray(10) { 2 }))
        repository.retryUnit(bookId, source, "c1", chain = true)
        awaitUniqueFinished(workName = ChapterDownloadWorker.workName(bookId, source.name, "c1"))
        awaitUniqueFinished(workName = ChapterDownloadWorker.workName(bookId, source.name, "c2"))
        runBlocking {
            assertTrue(database.chapterDao().getChapter("c1", bookId, source.name)!!.isDownloaded)
            assertTrue("chain = true chains into the next unit", database.chapterDao().getChapter("c2", bookId, source.name)!!.isDownloaded)
        }

        // Book B retried single: b1 succeeds, b2 is never enqueued.
        server.enqueue(bytesResponse(ByteArray(10) { 3 }))
        repository.retryUnit(bookB, source, "b-1", chain = false)
        awaitUniqueFinished(workName = ChapterDownloadWorker.workName(bookB, source.name, "b-1"))
        runBlocking {
            assertTrue(database.chapterDao().getChapter("b-1", bookB, source.name)!!.isDownloaded)
            assertTrue(
                "chain = false stays single",
                !database.chapterDao().getChapter("b-2", bookB, source.name)!!.isDownloaded,
            )
        }
        val workManager = WorkManager.getInstance(context)
        val b2Infos = workManager
            .getWorkInfosForUniqueWork(ChapterDownloadWorker.workName(bookB, source.name, "b-2")).get()
        assertTrue("no work was enqueued for the single retry's next unit", b2Infos.isEmpty())
    }

    // --- minor 2 (chain-cancel round): a download after a cancel replaces the prune ---

    @Test
    fun aDownloadAfterACancelReplacesThePendingPrune() = runBlocking {
        seedBookAndChapters()
        database.chapterDao().updateAudioUrl(
            "c2", bookId, source.name, server.url("/audio/c2.mp3").toString(), System.currentTimeMillis(),
        )
        val workManager = WorkManager.getInstance(context)
        // The unit fails; the cancel replaces the failed chain with the no-op
        // prune request, which sits ENQUEUED under the unit's unique name.
        server.enqueue(MockResponse().setResponseCode(404))
        val doomed = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookId,
                    ChapterDownloadWorker.KEY_SOURCE to source.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to "c2",
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .addTag(ChapterDownloadWorker.WORK_TAG_ROOT)
            .addTag(ChapterDownloadWorker.workTag(bookId, source.name))
            .addTag(ChapterDownloadWorker.bookTag(bookId, source.name))
            .build()
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName(bookId, source.name, "c2"),
            ExistingWorkPolicy.KEEP,
            doomed,
        )
        awaitFailed(workManager, doomed.id)
        repository.cancelBook(bookId, source)
        val pruneInfos = workManager
            .getWorkInfosForUniqueWork(ChapterDownloadWorker.workName(bookId, source.name, "c2")).get()
        assertTrue(
            "the prune sits enqueued under the unit's unique name: ${pruneInfos.map { it.state }}",
            pruneInfos.any { !it.state.isFinished && it.tags.contains(DownloadRepositoryImpl.PRUNE_TAG) },
        )

        // An immediate Download of the SAME unit: KEEP must not keep the
        // prune - the download replaces it and runs.
        server.enqueue(bytesResponse(ByteArray(24) { 5 }))
        repository.downloadChapter(
            org.readaloud.app.domain.model.Chapter(
                id = "c2", bookId = bookId, bookSource = source, position = 2,
                title = "Chapter Two", audioUrl = server.url("/audio/c2.mp3").toString(),
                durationMs = 1000L,
            ),
        )
        val downloadInfos = workManager
            .getWorkInfosForUniqueWork(ChapterDownloadWorker.workName(bookId, source.name, "c2")).get()
        assertTrue(
            "the pending work under the unit's name is the download (not the prune): " +
                downloadInfos.map { "${it.state}:${it.tags}" },
            downloadInfos.any { info ->
                !info.state.isFinished && info.tags.contains(ChapterDownloadWorker.WORK_TAG_ROOT)
            },
        )
        // And the download actually runs to completion.
        val pending = downloadInfos.first { !it.state.isFinished }
        WorkManagerTestInitHelper.getTestDriver(context)?.setAllConstraintsMet(pending.id)
        awaitUniqueFinished(workName = ChapterDownloadWorker.workName(bookId, source.name, "c2"))
        val target = File(bookDir(), "c2.mp3")
        runBlocking {
            val row = database.chapterDao().getChapter("c2", bookId, source.name)!!
            assertTrue("the download ran after the cancelled failure", row.isDownloaded)
            assertEquals(target.absolutePath, row.localPath)
        }
        assertEquals(24, target.length())
    }

    /** Polls the unique work until it is finished, meeting the CONNECTED constraint (M19) en route. */
    private suspend fun awaitUniqueFinished(workName: String) {
        val workManager = WorkManager.getInstance(context)
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val info = workManager.getWorkInfosForUniqueWork(workName).get().firstOrNull()
            if (info != null) {
                WorkManagerTestInitHelper.getTestDriver(context)?.let { driver ->
                    if (!info.state.isFinished) driver.setAllConstraintsMet(info.id)
                }
                if (info.state.isFinished) return
            }
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("unique work $workName did not finish; last ${info?.state}")
            }
            delay(20)
        }
    }

    @Test
    fun cancelBookPrunesTheFailedChainFromTheVisibleState() = runBlocking {
        seedBookAndChapters()
        // A unit that fails deterministically (the server 404s it), observed
        // through the F4.3 work state... the seeded rows carry fake URLs, so
        // point c2 at the server first.
        database.chapterDao().updateAudioUrl(
            "c2", bookId, source.name, server.url("/audio/c2.mp3").toString(), System.currentTimeMillis(),
        )
        server.enqueue(MockResponse().setResponseCode(404))
        val workManager = WorkManager.getInstance(context)
        val doomed = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to bookId,
                    ChapterDownloadWorker.KEY_SOURCE to source.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to "c2",
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .addTag(ChapterDownloadWorker.WORK_TAG_ROOT)
            .addTag(ChapterDownloadWorker.workTag(bookId, source.name))
            .addTag(ChapterDownloadWorker.bookTag(bookId, source.name))
            .build()
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName(bookId, source.name, "c2"),
            ExistingWorkPolicy.KEEP,
            doomed,
        )
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val info = workManager.getWorkInfoById(doomed.id).get()
            if (info != null && info.state == WorkInfo.State.FAILED) break
            if (android.os.SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("the unit never failed; last ${info?.state}")
            }
            Thread.sleep(20)
        }
        val failedBefore = repository.observeActiveDownloadWork().first()
        assertTrue(
            "the failure is visible before the cancel",
            failedBefore.any { it.bookId == bookId && it.failed },
        )

        repository.cancelBook(bookId, source)

        val after = repository.observeActiveDownloadWork().first()
        assertTrue(
            "the cancelled failure is pruned: $after",
            after.none { it.bookId == bookId },
        )
    }

    // --- F4.5 eviction ---

    private fun seedDownloadedBook(
        bookIdValue: String,
        sourceName: String,
        sizeBytes: Int,
        pinned: Boolean = false,
        lastPlayedAt: Long? = null,
        downloadedAt: Long = 1_000L,
    ): File = runBlocking {
        database.bookDao().cacheMetadata(
            BookEntity(
                id = bookIdValue, source = sourceName, title = "Book $bookIdValue", author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = null,
            ),
        )
        val chapter = ChapterEntity(
            id = "$bookIdValue-ch1", bookId = bookIdValue, bookSource = sourceName, position = 1,
            title = "Chapter One", audioUrl = "https://stored.example/$bookIdValue.mp3", durationMs = 1000L,
        )
        database.chapterDao().cacheChapters(bookIdValue, sourceName, listOf(chapter))
        val file = File(bookDir(sourceName, bookIdValue), "${bookIdValue}-ch1.mp3")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(sizeBytes) { 1 })
        database.chapterDao().updateDownloadStatus(chapter.id, chapter.bookId, chapter.bookSource, true, file.absolutePath, downloadedAt)
        database.bookDao().setPinned(bookIdValue, sourceName, pinned)
        lastPlayedAt?.let { database.bookDao().touchLastPlayed(bookIdValue, sourceName, it) }
        file
    }

    @Test
    fun evictionSkipsPinnedBooksAndEvictsTheOldestUnpinned() = runBlocking {
        // The PINNED book is the oldest candidate: the pass reaches it first
        // and must skip it, then evicts the next one.
        val pinned = seedDownloadedBook("pinned", source.name, 100, pinned = true, lastPlayedAt = 25L)
        val oldest = seedDownloadedBook("oldest", source.name, 100, lastPlayedAt = 50L)
        FakeHolder.settingsRepository.state.value =
            FakeHolder.settingsRepository.state.value.copy(cacheLimitBytes = 150, autoCleanup = true)

        repository.enforceCacheLimit()

        assertTrue("the pinned book is never evicted", pinned.exists())
        assertFalse("the oldest unpinned book is evicted", oldest.exists())
        runBlocking {
            assertTrue(
                "the flags are cleared, the rows stay",
                database.chapterDao().getChapters("oldest", source.name).all { !it.isDownloaded },
            )
        }
    }

    @Test
    fun evictionSkipsTheBookTheSessionHolds() = runBlocking {
        val held = seedDownloadedBook("held", source.name, 100, lastPlayedAt = 50L)
        val other = seedDownloadedBook("other", source.name, 100, lastPlayedAt = 100L)
        sessionHolder.set("held", source)
        FakeHolder.settingsRepository.state.value =
            FakeHolder.settingsRepository.state.value.copy(cacheLimitBytes = 150, autoCleanup = true)

        repository.enforceCacheLimit()

        assertTrue("the session-held book is never evicted", held.exists())
        assertFalse(other.exists())
    }

    @Test
    fun evictionSkipsBooksWithActiveWork() = runBlocking {
        val active = seedDownloadedBook("active", source.name, 100, lastPlayedAt = 50L)
        val other = seedDownloadedBook("other", source.name, 100, lastPlayedAt = 100L)
        val workManager = WorkManager.getInstance(context)
        val doomed = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    ChapterDownloadWorker.KEY_BOOK_ID to "active",
                    ChapterDownloadWorker.KEY_SOURCE to source.name,
                    ChapterDownloadWorker.KEY_UNIT_KEY to "active-ch1",
                    ChapterDownloadWorker.KEY_CHAIN to false,
                ),
            )
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build(),
            )
            .addTag(ChapterDownloadWorker.workTag("active", source.name))
            .addTag(ChapterDownloadWorker.bookTag("active", source.name))
            .build()
        // The work stays ENQUEUED (the CONNECTED constraint is never met in
        // the test): the eviction must see it as queued-or-running work and
        // skip the book.
        workManager.enqueueUniqueWork(
            ChapterDownloadWorker.workName("active", source.name, "active-ch1"),
            ExistingWorkPolicy.KEEP,
            doomed,
        )
        FakeHolder.settingsRepository.state.value =
            FakeHolder.settingsRepository.state.value.copy(cacheLimitBytes = 150, autoCleanup = true)

        repository.enforceCacheLimit()

        assertTrue("the book with queued work is never evicted", active.exists())
        assertFalse(other.exists())
    }

    @Test
    fun evictionSkipsTheTriggeringBook() = runBlocking {
        val trigger = seedDownloadedBook("trigger", source.name, 100, lastPlayedAt = 50L)
        val other = seedDownloadedBook("other", source.name, 100, lastPlayedAt = 100L)
        FakeHolder.settingsRepository.state.value =
            FakeHolder.settingsRepository.state.value.copy(cacheLimitBytes = 150, autoCleanup = true)

        repository.enforceCacheLimit(triggerBookId = "trigger", triggerSource = source)

        assertTrue("the triggering book is never evicted", trigger.exists())
        assertFalse(other.exists())
    }

    @Test
    fun aBookLargerThanTheLimitIsEvictedOnceWithoutLooping() = runBlocking {
        val huge = seedDownloadedBook("huge", source.name, 500, lastPlayedAt = 50L)
        FakeHolder.settingsRepository.state.value =
            FakeHolder.settingsRepository.state.value.copy(cacheLimitBytes = 100, autoCleanup = true)

        // One book alone exceeds the limit: evicted ONCE, the pass ends.
        repository.enforceCacheLimit()

        assertFalse("the oversized book is evicted", huge.exists())
        runBlocking {
            assertTrue(
                "no rows left flagged for the book",
                database.chapterDao().getChapters("huge", source.name).all { !it.isDownloaded },
            )
        }
    }

    @Test
    fun evictionOrdersByLastPlayedThenByDownloadedAt() = runBlocking {
        // book1 played most recently, book2 played earlier, book3 never
        // played: its download date (10) puts it FIRST. The limit (75) allows
        // exactly one survivor after two evictions of 50 each.
        seedDownloadedBook("played-new", source.name, 50, lastPlayedAt = 300L)
        val playedOld = seedDownloadedBook("played-old", source.name, 50, lastPlayedAt = 100L)
        val neverPlayed = seedDownloadedBook("never-played", source.name, 50, lastPlayedAt = null, downloadedAt = 10L)
        FakeHolder.settingsRepository.state.value =
            FakeHolder.settingsRepository.state.value.copy(cacheLimitBytes = 75, autoCleanup = true)

        repository.enforceCacheLimit()

        assertTrue("the most recently played book survives", bookDir(source.name, "played-new").exists())
        assertFalse("the never-played book goes first (downloaded_at only)", neverPlayed.exists())
        assertFalse("then the older played one", playedOld.exists())
    }

    @Test
    fun distinctPathsAreCountedOncePerFile() = runBlocking {
        // akniga: THREE rows share ONE file of 30 bytes. With per-row
        // accounting (the C4 bug) the book's size would read 90; the list and
        // the storage total must both see 30.
        database.bookDao().cacheMetadata(
            BookEntity(
                id = "akniga", source = BookSource.AKNINGA.name, title = "akniga Book", author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = null,
            ),
        )
        val shared = File(bookDir(BookSource.AKNINGA.name, "akniga"), "akniga-ch0.mp3")
        shared.parentFile!!.mkdirs()
        shared.writeBytes(ByteArray(30) { 1 })
        val rows = (0 until 3).map { index ->
            ChapterEntity(
                id = "akniga-ch$index", bookId = "akniga", bookSource = BookSource.AKNINGA.name,
                position = index + 1, title = "Chapter ${index + 1}",
                audioUrl = "https://akniga.example/book.mp3", durationMs = 60_000L,
                startOffsetMs = index * 60_000L,
            )
        }
        database.chapterDao().cacheChapters("akniga", BookSource.AKNINGA.name, rows)
        rows.forEach { row ->
            database.chapterDao().updateDownloadStatus(row.id, row.bookId, row.bookSource, true, shared.absolutePath, 1_000L)
        }
        seedDownloadedBook("single", source.name, 10, lastPlayedAt = 100L)

        val books = repository.getDownloadedBooks().first()
        assertEquals("the shared file counts once for the book", 30L, books.single { it.book.id == "akniga" }.sizeBytes)
        assertEquals(10L, books.single { it.book.id == "single" }.sizeBytes)

        val stats = repository.getCacheStats().first()
        assertEquals("the storage total sums DISTINCT paths", 40L, stats.usedBytes)
        assertEquals(2, stats.bookCount)
    }
    // --- M22: "Both" chains the copy after the last downloaded unit ---

    @Test
    fun aBothDownloadEnqueuesTheCopyAfterItsLastUnit() = runBlocking {
        // The book row (downloadBook inserts chapter rows with an FK to it).
        database.bookDao().cacheMetadata(
            BookEntity(
                id = bookId, source = source.name, title = "Book", author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = null,
            ),
        )
        FakeHolder.settingsRepository.state.value =
            FakeHolder.settingsRepository.state.value.copy(
                absUrl = server.url("/").toString(),
                absLibraryId = "lib1",
                absFolderId = "folder1",
                absWifiOnly = false,
            )
        // The graph's AbsClient reads its base from the pinned settings
        // DataStore (the settings REPOSITORY fake does not feed it).
        FakeHolder.settingsDataStore.updateData {
            it.toMutablePreferences().apply {
                this[androidx.datastore.preferences.core.stringPreferencesKey("abs_url")] =
                    server.url("/").toString()
            }
        }
        // Minor 11 (the re-check round): a PATH-based dispatcher, so the
        // request ORDER cannot skew the answers. The two download units
        // fetch their audio; the copy then runs its pre-upload lookup
        // (NotFound), POSTs the upload exactly once (200) and the scan
        // surfaces the item.
        var audioFetches = 0
        var searchRequests = 0
        var uploadRequests = 0
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when {
                request.path!!.startsWith("/audio/") -> {
                    audioFetches++
                    bytesResponse(ByteArray(10) { 1 })
                }
                request.path!!.contains("/search?q=") -> {
                    searchRequests++
                    MockResponse().setResponseCode(200)
                        .setBody(copySearchJson(if (uploadRequests == 0) null else "copied-item"))
                }
                request.path!!.startsWith("/api/upload") -> {
                    uploadRequests++
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }

        repository.downloadBook(
            bookId, source,
            listOf(
                ChapterEntity(
                    id = "c1", bookId = bookId, bookSource = source.name, position = 1,
                    title = "Chapter One", audioUrl = server.url("/audio/c1.mp3").toString(), durationMs = 1000L,
                ),
                ChapterEntity(
                    id = "c2", bookId = bookId, bookSource = source.name, position = 2,
                    title = "Chapter Two", audioUrl = server.url("/audio/c2.mp3").toString(), durationMs = 1000L,
                ),
            ).map { it.toDomain() },
            copyAfter = true,
        )

        // Both download units run (constraints met by the driver), then the
        // copy-after tail enqueues the copy work, which uploads the freshly
        // downloaded files.
        val workManager = WorkManager.getInstance(context)
        val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
        var copied = false
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val driver = WorkManagerTestInitHelper.getTestDriver(context)
            workManager.getWorkInfosByTag(org.readaloud.app.data.download.ChapterDownloadWorker.bookTag(bookId, source.name)).get()
                .filter { !it.state.isFinished }
                .forEach { driver?.setAllConstraintsMet(it.id) }
            workManager.getWorkInfosByTag(
                org.readaloud.app.data.download.AbsCopyWorker.COPY_BOOK_TAG_PREFIX + "$source:$bookId",
            ).get()
                .filter { !it.state.isFinished }
                .forEach { driver?.setAllConstraintsMet(it.id) }
            val copy = FakeHolder.serverCopyRepository.copies.value.firstOrNull()
            if (copy != null && copy.status == CopyStatus.COPIED) {
                copied = true
                break
            }
            delay(20)
        }
        assertTrue("the Both download's copy completed after the last unit", copied)
        assertTrue(
            "both chapters downloaded before the copy",
            database.chapterDao().getChapters(bookId, source.name).all { it.isDownloaded },
        )
        val copy = FakeHolder.serverCopyRepository.copies.value.single()
        assertEquals(bookId, copy.bookId)
        // Minor 11: the MANDATORY lookup was requested, and EXACTLY ONE
        // upload reached the server.
        assertTrue("the pre-upload lookup was requested", searchRequests >= 1)
        assertEquals("exactly one upload", 1, uploadRequests)
    }

    @Test
    fun bothCopyAfterOnAPendingScanRowNeverUploads() = runBlocking {
        // Blocker 1 (the re-check round): a FAILED_PENDING_SCAN row keeps its
        // marker through the BOTH path - the copy-after enqueues a POLL-ONLY
        // attempt (no upload reaches the server, only lookups) and the scan
        // surfaces the item the first send created.
        var audioFetches = 0
        var searchRequests = 0
        var uploadRequests = 0
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when {
                request.path!!.startsWith("/audio/") -> {
                    audioFetches++
                    bytesResponse(ByteArray(10) { 2 })
                }
                request.path!!.contains("/search?q=") -> {
                    searchRequests++
                    // The scan catches up on the second lookup.
                    MockResponse().setResponseCode(200)
                        .setBody(copySearchJson(if (searchRequests < 2) null else "scanned-item"))
                }
                request.path!!.startsWith("/api/upload") -> {
                    uploadRequests++
                    MockResponse().setResponseCode(200).setBody("OK")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            database.bookDao().cacheMetadata(
                BookEntity(
                    id = bookId, source = source.name, title = "Book", author = "Author",
                    genre = null, description = null, coverUrl = null, durationMs = null,
                ),
            )
            // The marker row from an earlier ambiguous send.
            FakeHolder.serverCopyRepository.upsert(
                org.readaloud.app.domain.model.ServerCopy(
                    bookKey = "$source:$bookId",
                    status = CopyStatus.FAILED_PENDING_SCAN,
                    bookId = bookId,
                    source = source.name,
                    title = "Book",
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

        repository.downloadBook(
            bookId, source,
            listOf(
                ChapterEntity(
                    id = "c1", bookId = bookId, bookSource = source.name, position = 1,
                    title = "Chapter One", audioUrl = server.url("/audio/c1.mp3").toString(), durationMs = 1000L,
                ),
            ).map { it.toDomain() },
            copyAfter = true,
        )

        val workManager = WorkManager.getInstance(context)
        val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
        var copied = false
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val driver = WorkManagerTestInitHelper.getTestDriver(context)
            workManager.getWorkInfosByTag(org.readaloud.app.data.download.ChapterDownloadWorker.bookTag(bookId, source.name)).get()
                .filter { !it.state.isFinished }
                .forEach { driver?.setAllConstraintsMet(it.id) }
            workManager.getWorkInfosByTag(
                org.readaloud.app.data.download.AbsCopyWorker.COPY_BOOK_TAG_PREFIX + "$source:$bookId",
            ).get()
                .filter { !it.state.isFinished }
                .forEach { driver?.setAllConstraintsMet(it.id) }
            val copy = FakeHolder.serverCopyRepository.copies.value.firstOrNull()
            if (copy?.status == CopyStatus.COPIED) {
                copied = true
                break
            }
            delay(20)
        }
        assertTrue("the poll-only attempt surfaced the item", copied)
        assertEquals("the marker row was NEVER reset", "scanned-item",
            FakeHolder.serverCopyRepository.copies.value.single().itemId)
        assertTrue("only lookups ran", searchRequests >= 2)
        assertEquals("NO upload reached the server", 0, uploadRequests)
    }

    /** The search answer for the copy's pre-upload lookup (no matching item). */
    private fun copySearchJson(itemId: String?): String {
        val parts = buildList {
            itemId?.let {
                add("""{"libraryItem":{"id":"$it","media":{"metadata":{"title":"Book","authorName":"Author"}}}}""")
            }
        }
        return """{"book":[${parts.joinToString(",")}]}"""
    }
}
