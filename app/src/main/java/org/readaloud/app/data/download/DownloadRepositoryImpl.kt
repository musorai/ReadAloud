package org.readaloud.app.data.download

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CacheStats
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.DownloadedBook
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Download management over the per-chapter WorkManager chain (Task 4.1-4.3).
 *
 * Deletion policy: deleteDownload removes chapter rows and files but keeps the
 * book row, so an existing bookmark survives a download deletion.
 *
 * Persistence integrity (review remediation plan F1.4, finding C1): downloads
 * only ensure a chapter ROW exists (INSERT OR IGNORE). They never rewrite
 * rows, so download state cached by a details load can never be reset here.
 */
@Singleton
class DownloadRepositoryImpl @Inject constructor(
    private val chapterDao: ChapterDao,
    private val bookDao: BookDao,
    private val settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
) : DownloadRepository {

    override suspend fun downloadBook(bookId: String, source: BookSource, chapters: List<Chapter>) {
        if (chapters.isEmpty()) return
        // Rows only, never rewrites: an existing row keeps its state (the
        // book's chapters come from the persisted details, so they exist).
        chapters.forEach { chapter -> chapterDao.insertOrIgnore(chapter.toEntity()) }
        // Server-cached books are pinned by default (settled decision): auto-
        // cleanup must not evict what the user explicitly cached from their
        // server. The size limit keeps applying to everything else.
        if (source == BookSource.ABS_SERVER) {
            bookDao.setPinned(bookId, source.name, true)
        }
        val first = chapters.minByOrNull { it.position } ?: return
        ChapterDownloadWorker.enqueue(context, bookId, source, first)
    }

    override suspend fun downloadChapter(chapter: Chapter) {
        chapterDao.insertOrIgnore(chapter.toEntity())
        ChapterDownloadWorker.enqueue(context, chapter.bookId, chapter.bookSource, chapter)
    }

    override fun getDownloadedBooks(): Flow<List<DownloadedBook>> =
        combine(
            chapterDao.observeBooksWithDownloads(),
            chapterDao.observeAllChapters(),
        ) { bookEntities, allChapters ->
            bookEntities.map { bookEntity ->
                val bookChapters = allChapters.filter { it.bookId == bookEntity.id && it.bookSource == bookEntity.source }
                val downloaded = bookChapters.filter { it.isDownloaded }
                DownloadedBook(
                    book = bookEntity.toDomain(),
                    downloadedChapters = downloaded.size,
                    totalChapters = bookChapters.size,
                    sizeBytes = downloaded.sumOf { it.fileSize() },
                    isPinned = bookEntity.isPinned,
                )
            }
        }

    override suspend fun cancelBook(bookId: String) {
        WorkManager.getInstance(context).cancelAllWorkByTag(ChapterDownloadWorker.bookTag(bookId))
    }

    override suspend fun deleteDownload(bookId: String, source: BookSource) = withContext(Dispatchers.IO) {
        // Cancel queued/running chapter work first, so nothing can recreate
        // what this is about to delete (review remediation plan F1.6, A29).
        // The operation is awaited: after this returns, every QUEUED chain
        // member of this book is cancelled.
        catching {
            WorkManager.getInstance(context)
                .cancelAllWorkByTag(ChapterDownloadWorker.bookTag(bookId))
                .await()
        }
        // Cancelling does not stop an already-RUNNING worker: wait (bounded)
        // until no work under the tag is running before touching its files.
        awaitNoRunningWork(bookId)
        val chapters = chapterDao.getChapters(bookId, source.name)
        chapters.filter { it.isDownloaded }.forEach { chapter ->
            chapter.localPath?.let { path -> catching { File(path).delete() } }
        }
        // The whole book directory goes: this also clears files orphaned by
        // the C1 bug (rows gone, files left), the hotfix lever until the F4.6
        // reconciler ships.
        catching {
            File(File(context.filesDir, "downloads"), "${source.name}/$bookId")
                .deleteRecursively()
        }
        // The rows survive with their download state cleared: the cached
        // chapter metadata backs Continue Listening progress and offline
        // detail views. Only the files and flags are gone.
        chapterDao.clearDownloadState(bookId, source.name)
        // Book row intentionally kept so bookmarks survive download deletion
    }

    /**
     * Waits (bounded) until no work under the book's tag is RUNNING, so a
     * worker that already started cannot re-write a file after deletion.
     */
    private suspend fun awaitNoRunningWork(bookId: String) {
        val tag = ChapterDownloadWorker.bookTag(bookId)
        val deadline = android.os.SystemClock.elapsedRealtime() + RUNNING_WAIT_MS
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val running = catching {
                WorkManager.getInstance(context).getWorkInfosByTag(tag).get()
                    .any { it.state == WorkInfo.State.RUNNING }
            }.getOrDefault(false)
            if (!running) return
            delay(50)
        }
    }

    override suspend fun setPinned(bookId: String, source: BookSource, pinned: Boolean) {
        bookDao.setPinned(bookId, source.name, pinned)
    }

    override suspend fun enforceCacheLimit() {
        val settings = settingsRepository.settings.first()
        val limit = settings.cacheLimitBytes
        if (!settings.autoCleanup) return

        val bookEntities = chapterDao.observeBooksWithDownloads().first()
        if (bookEntities.isEmpty()) return
        val allChapters = chapterDao.observeAllChapters().first()

        data class BookInfo(
            val bookId: String,
            val source: String,
            val sizeBytes: Long,
            val orderKey: Long,
            val isPinned: Boolean,
        )

        val infos = bookEntities.map { book ->
            val downloaded = allChapters.filter { it.bookId == book.id && it.bookSource == book.source && it.isDownloaded }
            BookInfo(
                bookId = book.id,
                source = book.source,
                sizeBytes = downloaded.sumOf { it.fileSize() },
                orderKey = book.lastPlayedAt
                    ?: downloaded.maxOfOrNull { it.downloadedAt ?: 0L }
                    ?: 0L,
                isPinned = book.isPinned,
            )
        }

        var total = infos.sumOf { it.sizeBytes }
        if (total <= limit) return

        infos
            .filter { !it.isPinned }
            .sortedBy { it.orderKey }
            .forEach { info ->
                if (total <= limit) return
                val chapters = chapterDao.getChapters(info.bookId, info.source)
                chapters.filter { it.isDownloaded }.forEach { chapter ->
                    chapter.localPath?.let { path -> catching { File(path).delete() } }
                }
                chapterDao.deleteForBook(info.bookId, info.source)
                total -= info.sizeBytes
            }
    }

    override fun getCacheStats(): Flow<CacheStats> =
        combine(
            chapterDao.observeAllDownloaded(),
            settingsRepository.settings,
        ) { downloaded, settings ->
            CacheStats(
                usedBytes = downloaded.sumOf { it.fileSize() },
                limitBytes = settings.cacheLimitBytes,
                bookCount = downloaded.map { "${it.bookId}:${it.bookSource}" }.distinct().size,
            )
        }

    private fun org.readaloud.app.data.local.db.entity.ChapterEntity.fileSize(): Long =
        localPath?.let { path -> catching { File(path).length() }.getOrDefault(0L) } ?: 0L

    private companion object {
        /** Bounded wait for an in-flight worker to notice its cancellation. */
        const val RUNNING_WAIT_MS = 5_000L
    }
}