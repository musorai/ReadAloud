package org.readaloud.app.data.download

import android.content.Context
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Download management over the per-chapter WorkManager chain (Task 4.1-4.3).
 *
 * Deletion policy: deleteDownload removes chapter rows and files but keeps the
 * book row, so an existing bookmark survives a download deletion.
 */
@Singleton
class DownloadRepositoryImpl @Inject constructor(
    private val chapterDao: ChapterDao,
    private val bookDao: BookDao,
    private val settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
) : DownloadRepository {

    override suspend fun downloadBook(bookId: String, source: BookSource, chapters: List<Chapter>) {
        // Entitlement gate (Yandex plan Y2.6/R2): locked chapters are never
        // enqueueable - the download set is the current session's playable set.
        val eligible = chapters.filter { !it.locked }
        if (eligible.isEmpty()) return
        chapterDao.upsertAll(chapters.map { it.toEntity() })
        // Server-cached books are pinned by default (settled decision): auto-
        // cleanup must not evict what the user explicitly cached from their
        // server. The size limit keeps applying to everything else.
        if (source == BookSource.ABS_SERVER) {
            bookDao.setPinned(bookId, source.name, true)
        }
        val first = eligible.minByOrNull { it.position } ?: return
        ChapterDownloadWorker.enqueue(context, bookId, source, first)
    }

    override suspend fun downloadChapter(chapter: Chapter) {
        if (chapter.locked) return // entitlement gate (plan R2): never enqueueable
        chapterDao.upsertAll(listOf(chapter.toEntity()))
        ChapterDownloadWorker.enqueue(context, chapter.bookId, chapter.bookSource, chapter)
    }

    override fun getDownloadedBooks(): Flow<List<DownloadedBook>> =
        combine(
            chapterDao.observeBooksWithDownloads(),
            chapterDao.observeAllChapters(),
        ) { bookEntities, allChapters ->
            bookEntities.map { bookEntity ->
                val bookChapters = allChapters.filter { it.bookId == bookEntity.id && it.bookSource == bookEntity.source }
                // Entitlement honesty (plan R19): locked rows are not part of
                // the downloadable total - the aggregate count never implies
                // locked chapters will download.
                val downloadableChapters = bookChapters.filter { !it.locked }
                val downloaded = bookChapters.filter { it.isDownloaded }
                DownloadedBook(
                    book = bookEntity.toDomain(),
                    downloadedChapters = downloaded.size,
                    totalChapters = downloadableChapters.size,
                    sizeBytes = downloaded.sumOf { it.fileSize() },
                    isPinned = bookEntity.isPinned,
                )
            }
        }

    override suspend fun cancelBook(bookId: String) {
        WorkManager.getInstance(context).cancelAllWorkByTag(ChapterDownloadWorker.bookTag(bookId))
    }

    override suspend fun deleteDownload(bookId: String, source: BookSource) {
        val chapters = chapterDao.getChapters(bookId, source.name)
        chapters.filter { it.isDownloaded }.forEach { chapter ->
            chapter.localPath?.let { path -> runCatching { File(path).delete() } }
        }
        chapterDao.deleteForBook(bookId, source.name)
        // Book row intentionally kept so bookmarks survive download deletion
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
                    chapter.localPath?.let { path -> runCatching { File(path).delete() } }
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
        localPath?.let { path -> runCatching { File(path).length() }.getOrDefault(0L) } ?: 0L
}