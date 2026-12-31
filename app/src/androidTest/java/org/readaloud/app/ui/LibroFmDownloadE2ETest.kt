// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.data.download.LibroFmDownloadWorker
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.remote.librofm.LibroFmAuthManager
import org.readaloud.app.data.remote.librofm.LibroFmPlayback
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.testing.LibroFmRewriteTarget
import org.readaloud.app.testing.awaitFinishedWork
import org.readaloud.app.testing.WorkManagerTestRule

/**
 * The libro.fm DOWNLOAD pipeline end to end on a device (LIBROFM provider
 * design 7, plan L3; the librofm-specific instrumented suite the plan
 * requires): the seeded session + owned library -> manifest -> ZIP part
 * served by a MockWebServer through the CdnRewrite interceptor -> extraction
 * -> the atomic commit (rows with localPath, isDownloaded, the empty-URL
 * sentinel) -> the deletion policy (rows + files + progress go together).
 *
 * The copy gate's worker-tier refusal runs here too: an anonymous book's
 * copy fails visibly through the fresh-entitlement assert (plan L3.6/P4).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class LibroFmDownloadE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @Inject
    lateinit var chapterDao: ChapterDao

    @Inject
    lateinit var bookDao: BookDao

    @Inject
    lateinit var secretStore: SecureSecretStore

    @Inject
    lateinit var authManager: LibroFmAuthManager

    @Inject
    lateinit var playbackRepository: org.readaloud.app.domain.repository.PlaybackRepository

    @Inject
    lateinit var database: org.readaloud.app.data.local.db.ReadAloudDatabase

    @dagger.hilt.android.qualifiers.ApplicationContext
    @Inject
    lateinit var appContext: android.content.Context

    /** The REAL download repository over the test graph's database (the E2E
     *  graph's DownloadRepository binding is the FakeDownloadRepository -
     *  the fake records calls instead of running the LIBROFM lifecycle, so
     *  the download/deletion policy must be exercised through the real
     *  impl directly, the ChapterDownloadWorkerTest pattern). The Litres
     *  collaborators are constructor-required but dormant (DormantLitresStack). */
    private fun realRepository(): org.readaloud.app.data.download.DownloadRepositoryImpl {
        val litres = org.readaloud.app.testing.DormantLitresStack.over(database)
        return org.readaloud.app.data.download.DownloadRepositoryImpl(
            chapterDao,
            bookDao,
            org.readaloud.app.testing.FakeHolder.settingsRepository,
            org.readaloud.app.service.PlaybackSessionHolder(),
            org.readaloud.app.data.download.DownloadLocks(),
            playbackRepository,
            litres.bookRepository,
            litres.sessionBootstrap,
            org.readaloud.app.testing.DormantYoutubeStack.over(database),
            appContext,
        )
    }

    private lateinit var server: MockWebServer
    private lateinit var workManager: WorkManager
    private var signedIn = true

    private val isbn = "9781427201447"

    private val detailsJson = """
        {"user_info":{"signed_in":true},"data":{"audiobook":{
            "title":"Dune","isbn":9781427201447,"authors":["Frank Herbert"],
            "cover_url":"//covers.libro.fm/9781427201447_1120.jpg",
            "audiobook_info":{"narrators":["Scott Brick"],"duration":75724,
                "track_count":2,"parts_count":1,"audio_language":"eng",
                "ai_narrated":false},
            "genres":[{"id":13,"name":"Science Fiction"}],
            "series":"Dune","series_num":1
        },
        "sample_url":null,
        "purchase_info":{"price":43.84,"for_sale":true,"requires_drm":false,"owned":false}}}
    """.trimIndent()

    private val libraryJson = """
        {"user_info":{"signed_in":true},"audiobooks":[{
            "title":"Dune","isbn":9781427201447,"authors":["Frank Herbert"]
        }],"page":1,"pending_preorders":[],"tags":[],"total_pages":1}
    """.trimIndent()

    private fun manifestJson(partUrl: String) = """
        {"isbn":9781427201447,"expires_at":"2026-12-12T19:00:41.854Z",
         "parts":[{"url":"$partUrl","size_bytes":1200}],
         "tracks":[
            {"number":1,"chapter_title":"Chapter 1","length_msec":511000,"length_sec":511},
            {"number":2,"chapter_title":"Chapter 2","length_msec":724000,"length_sec":724}]}
    """.trimIndent()

    private fun zipBytes(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            listOf("Track 001.mp3" to 64, "Track 002.mp3" to 64).forEach { (name, size) ->
                zip.putNextEntry(java.util.zip.ZipEntry(name))
                zip.write(ByteArray(size) { i -> i.toByte() })
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Before
    fun setUp() {
        // The rewrite knob MUST be set before the graph injects: the test
        // graph's LibroFmApi provider captures the target at provide time.
        server = MockWebServer()
        server.start()
        workManager = WorkManager.getInstance(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        LibroFmRewriteTarget.baseUrl = server.url("/").toString().trimEnd('/')
        hiltRule.inject()
        runBlocking {
            bookDao.insertOrIgnore(
                BookEntity(
                    id = isbn, source = BookSource.LIBRO_FM.name, title = "Dune",
                    author = "Frank Herbert", genre = null, description = null,
                    coverUrl = null, durationMs = null,
                ),
            )
            secretStore.save(SecretKey.LIBRO_FM_TOKEN, "e2e-token")
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("part-001.zip") ->
                        MockResponse().setBody(okio.Buffer().write(zipBytes()))
                    path.contains("library") -> MockResponse().setBody(libraryJson)
                    path.contains("audiobook_details") -> MockResponse().setBody(detailsJson)
                    path.contains("download-manifest") ->
                        MockResponse().setBody(manifestJson(server.url("/part-001.zip").toString()))
                    else -> MockResponse().setBody("{}")
                }
            }
        }
    }

    /** The sign-in seam for this E2E: the token is seeded into the store
     *  directly (the login endpoint's own contract is covered by the JVM
     *  auth-manager tests); the worker reads the store the same way. */
    @After
    fun tearDown() {
        LibroFmRewriteTarget.baseUrl = null
        server.shutdown()
    }

    private suspend fun rows() = chapterDao.getVisibleChapters(isbn, BookSource.LIBRO_FM.name)

    private suspend fun awaitRows(count: Int, timeoutMillis: Long = 15_000): List<org.readaloud.app.data.local.db.entity.ChapterEntity> {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val rows = rows().filter { it.isDownloaded }
            if (rows.size >= count) return rows
            Thread.sleep(200)
        }
        return rows().filter { it.isDownloaded }
    }

    @Test
    fun downloadCommitsRowsAndLocalFiles() = runBlocking {
        // The owned tier: sign-in seeded, the library says owned, the manifest
        // serves one ZIP part, the worker commits the local rows.
        realRepository().downloadBook(isbn, BookSource.LIBRO_FM, emptyList())
        // The real impl enqueued the worker under the shared tag convention.
        val request = workManager.getWorkInfosByTag(
            "download:${BookSource.LIBRO_FM.name}:$isbn",
        ).get().firstOrNull() ?: error("no work enqueued")
        val driver = androidx.work.testing.WorkManagerTestInitHelper.getTestDriver(appContext)
            ?: error("no test driver")
        driver.setAllConstraintsMet(request.id)
        val finished = workManager.awaitFinishedWork(request.id)
        // Surface the worker's own outcome: a FAILED state carries the
        // KEY_FAILED message (corrupt zip / guard / session / space).
        assertEquals(
            "worker must succeed (output: ${finished.outputData})",
            WorkInfo.State.SUCCEEDED,
            finished.state,
        )

        val rows = rows()
        assertEquals("both chapters committed", 2, rows.size)
        rows.forEach { row ->
            assertTrue("isDownloaded set", row.isDownloaded)
            assertNotNull("localPath set", row.localPath)
            val f = java.io.File(row.localPath!!)
            assertTrue("file exists on disk", f.exists() && f.length() > 0)
            assertEquals("the empty-URL sentinel (design 6)", "", row.audioUrl)
            assertTrue("staging cleaned: no .part files remain", !f.name.endsWith(".part"))
            assertTrue("playable per the predicate", LibroFmPlayback.isPlayable(row.toDomain()))
        }
        assertEquals("manifest titles carried", "Chapter 1", rows[0].title)
        assertEquals(511000L, rows[0].durationMs)
    }

    @Test
    fun deletionRemovesRowsFilesAndProgress() = runBlocking {
        // The row-existence invariant (design 6): the deletion deletes rows +
        // progress + files (NOT the other sources' clearDownloadState).
        downloadCommitsRowsAndLocalFiles()
        val before = rows()
        assertTrue(before.isNotEmpty())
        val paths = before.mapNotNull { it.localPath }

        realRepository().deleteDownload(isbn, BookSource.LIBRO_FM)

        val after = rows()
        assertEquals(
            "rows deleted with their audio (ids=${after.map { it.id + "/dl=" + it.isDownloaded + "/stale-kept" }})",
            0,
            after.size,
        )
        paths.forEach { path -> assertFalse("file deleted", java.io.File(path).exists()) }
        assertNull(
            "progress cleared with the rows",
            org.readaloud.app.testing.FakeHolder.playbackRepository.getPosition(isbn, BookSource.LIBRO_FM),
        )
    }

    @Test
    fun anonymousCopyIsRefusedByTheWorkerGate() = runBlocking {
        // Layer 4 (plan L3.6/P9): no session -> the fresh entitlement gate
        // fails the copy visibly; nothing uploads, nothing is marked copied.
        secretStore.delete(SecretKey.LIBRO_FM_TOKEN)
        val appSettings = org.readaloud.app.domain.model.AppSettings(
            absUrl = server.url("/").toString(),
        )
        org.readaloud.app.testing.FakeHolder.settingsRepository.state.value = appSettings
        val copyKey = "librofm-copy-e2e"
        org.readaloud.app.data.download.AbsCopyWorker.enqueue(
            context = androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            bookKey = copyKey,
            bookId = isbn,
            source = BookSource.LIBRO_FM.name,
            title = "Dune",
            author = "Frank Herbert",
            keepLocal = false,
            wifiOnly = false,
            destination = org.readaloud.app.data.download.AbsCopyDestination(
                serverUrl = appSettings.absUrl,
                libraryId = appSettings.absLibraryId,
                folderId = appSettings.absFolderId,
            ),
        )
        // The CONNECTED constraint (wifiOnly=false) needs the test driver.
        val appContext = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val driver = androidx.work.testing.WorkManagerTestInitHelper.getTestDriver(appContext)
            ?: error("no test driver")
        workManager.getWorkInfosByTag(
            org.readaloud.app.data.download.AbsCopyWorker.COPY_BOOK_TAG_PREFIX + copyKey,
        ).get().filter { !it.state.isFinished }.forEach { driver.setAllConstraintsMet(it.id) }
        val deadline = System.currentTimeMillis() + 15_000
        var state: WorkInfo.State? = null
        while (System.currentTimeMillis() < deadline) {
            state = workManager.getWorkInfosByTag(
                org.readaloud.app.data.download.AbsCopyWorker.COPY_BOOK_TAG_PREFIX + copyKey,
            ).get().firstOrNull()?.state
            if (state != null && state.isFinished) break
            Thread.sleep(200)
        }
        assertEquals(
            "the anonymous copy fails at the worker gate",
            WorkInfo.State.FAILED,
            state,
        )
    }

}
