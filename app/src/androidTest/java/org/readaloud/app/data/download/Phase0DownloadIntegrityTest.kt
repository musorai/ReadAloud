// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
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
import org.readaloud.app.data.local.prefs.SettingsRepositoryImpl
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.service.PlaybackSessionHolder
import org.readaloud.app.testing.DormantLitresStack
import org.readaloud.app.testing.DormantYoutubeStack
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.FakePlaybackRepository
import org.readaloud.app.testing.WorkManagerTestRule
import org.readaloud.app.testing.awaitFinishedWork

@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class Phase0DownloadIntegrityTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @Inject
    lateinit var database: ReadAloudDatabase

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var repository: DownloadRepositoryImpl

    @Before
    fun setUp() {
        hiltRule.inject()
        FakeHolder.reset()
        repository = newRepository(FakeHolder.settingsRepository)
        clean()
    }

    private fun newRepository(settings: SettingsRepository): DownloadRepositoryImpl {
        val litres = DormantLitresStack.over(database)
        return DownloadRepositoryImpl(
            database.chapterDao(),
            database.bookDao(),
            settings,
            PlaybackSessionHolder(),
            DownloadLocks(),
            FakePlaybackRepository(),
            litres.bookRepository,
            litres.sessionBootstrap,
            DormantYoutubeStack.over(database),
            context,
        )
    }

    @After
    fun tearDown() = clean()

    private fun clean() {
        listOf("phase0-a", "phase0-b").forEach {
            File(context.filesDir, "downloads/LIBRIVOX/$it").deleteRecursively()
        }
    }

    private fun bookDir(id: String) = File(context.filesDir, "downloads/LIBRIVOX/$id")

    private fun seedDownload(id: String, lastPlayedAt: Long, files: List<File>) = runBlocking {
        database.bookDao().cacheMetadata(
            BookEntity(
                id = id, source = BookSource.LIBRIVOX.name, title = id, author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = null,
            ),
        )
        val rows = files.mapIndexed { index, file ->
            ChapterEntity(
                id = "$id-c$index", bookId = id, bookSource = BookSource.LIBRIVOX.name,
                position = index + 1, title = "Chapter $index",
                audioUrl = "https://audio.example/$id/$index.mp3", durationMs = 1_000L,
            )
        }
        database.chapterDao().cacheChapters(id, BookSource.LIBRIVOX.name, rows)
        rows.zip(files).forEach { (row, file) ->
            database.chapterDao().updateDownloadStatus(
                row.id, id, BookSource.LIBRIVOX.name, true, file.absolutePath, 1_000L,
            )
        }
        database.bookDao().touchLastPlayed(id, BookSource.LIBRIVOX.name, lastPlayedAt)
    }

    @Test
    fun deletionPreservesSiblingFilesAndCountsOnlyRemovedBytes() = runBlocking {
        val dirA = bookDir("phase0-a")
        dirA.mkdirs()
        val referenced = File(dirA, "referenced.mp3").apply { writeBytes(ByteArray(60)) }
        val part = File(dirA, "referenced.part").apply { writeBytes(ByteArray(12)) }
        val sibling = File(dirA, "sibling.mp3").apply { writeBytes(ByteArray(9)) }
        val webmOrphan = File(dirA, "orphan.webm").apply { writeBytes(ByteArray(11)) }
        assertEquals("webm", contentTypeExtension("audio/webm"))
        val blocked = File(dirA, "blocked.mp3").apply {
            mkdirs()
            File(this, "nested.mp3").writeBytes(ByteArray(7))
        }
        val fileB = File(bookDir("phase0-b"), "b.mp3").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(50))
        }
        seedDownload("phase0-a", 50, listOf(referenced, blocked))
        seedDownload("phase0-b", 100, listOf(fileB))
        assertTrue("the partial-delete fixture has accounted bytes", blocked.length() > 0)
        FakeHolder.settingsRepository.state.value = FakeHolder.settingsRepository.state.value.copy(
            autoCleanup = true,
            cacheLimitBytes = 50,
        )

        repository.enforceCacheLimit()

        assertFalse("the referenced file is deleted", referenced.exists())
        assertFalse("its partial file is deleted", part.exists())
        assertTrue("an unreferenced sibling survives", sibling.exists())
        assertTrue("a path whose deletion failed survives", blocked.exists())
        assertFalse(
            "only actually removed bytes are decremented, so the next candidate is evicted",
            fileB.exists(),
        )

        val reconcile = OneTimeWorkRequestBuilder<DownloadReconcilerWorker>().build()
        WorkManager.getInstance(context).enqueue(reconcile)
        val reconciled = WorkManager.getInstance(context).awaitFinishedWork(reconcile.id)
        assertEquals(WorkInfo.State.SUCCEEDED, reconciled.state)
        assertFalse("a no-row WebM audio orphan is reconciled", webmOrphan.exists())
    }

    @Test
    fun rootDownloadTagsWifiAndFailureKindsRemainIndependent() = runBlocking {
        val settings = SettingsRepositoryImpl(FakeHolder.settingsDataStore)
        val realSettingsRepository = newRepository(settings)
        settings.setAbsWifiOnly(true)
        val downloadWifiOnly = booleanPreferencesKey("download_wifi_only")
        FakeHolder.settingsDataStore.updateData {
            it.toMutablePreferences().apply { this[downloadWifiOnly] = true }
        }
        val chapter = ChapterEntity(
            id = "wifi-c1", bookId = "phase0-wifi", bookSource = BookSource.LIBRIVOX.name,
            position = 1, title = "Chapter", audioUrl = "https://audio.example/wifi.mp3",
            durationMs = 1_000L,
        )
        database.bookDao().cacheMetadata(
            BookEntity(
                id = chapter.bookId, source = chapter.bookSource, title = "Wi-Fi", author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = null,
            ),
        )

        realSettingsRepository.downloadBook(
            chapter.bookId, BookSource.LIBRIVOX, listOf(chapter.toDomain()), copyAfter = false,
        )
        realSettingsRepository.downloadBook("phase0-libro", BookSource.LIBRO_FM, emptyList())
        FakeHolder.settingsDataStore.updateData {
            it.toMutablePreferences().apply { this[downloadWifiOnly] = false }
        }
        realSettingsRepository.downloadBook("phase0-connected-libro", BookSource.LIBRO_FM, emptyList())

        val workManager = WorkManager.getInstance(context)
        val generic = workManager.getWorkInfosByTag(
            ChapterDownloadWorker.workTag(chapter.bookId, BookSource.LIBRIVOX.name),
        ).get().single()
        val libro = workManager.getWorkInfosByTag(
            ChapterDownloadWorker.workTag("phase0-libro", BookSource.LIBRO_FM.name),
        ).get().single()
        val connectedLibro = workManager.getWorkInfosByTag(
            ChapterDownloadWorker.workTag("phase0-connected-libro", BookSource.LIBRO_FM.name),
        ).get().single()
        listOf(generic, libro).forEach { info ->
            assertTrue("the root download tag is present", ChapterDownloadWorker.WORK_TAG_ROOT in info.tags)
            assertEquals(NetworkType.UNMETERED, info.constraints.requiredNetworkType)
        }
        assertTrue(ChapterDownloadWorker.bookTag("phase0-libro", BookSource.LIBRO_FM.name) in libro.tags)
        assertEquals("ABS upload Wi-Fi does not force device downloads to Wi-Fi",
            NetworkType.CONNECTED, connectedLibro.constraints.requiredNetworkType)
        assertTrue(settings.settings.first().absWifiOnly)

        WorkManagerTestInitHelper.getTestDriver(context)?.setAllConstraintsMet(libro.id)
        val failed = workManager.awaitFinishedWork(libro.id)
        assertEquals(
            "librofm-session-expired",
            failed.outputData.getString(ChapterDownloadWorker.KEY_FAILURE_KIND),
        )
        val ui = realSettingsRepository.observeActiveDownloadWork().first()
            .single { it.bookId == "phase0-libro" }
        assertEquals("librofm-session-expired", ui.failureKind)
    }
}
