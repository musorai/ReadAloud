package org.readaloud.app.data.download

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CacheStats
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.DownloadWorkUi
import org.readaloud.app.domain.model.DownloadedBook
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.service.PlaybackSessionHolder
import org.readaloud.app.util.catching
import java.io.File

/**
 * Download management over the per-UNIT WorkManager chain (review remediation
 * plan F4.1-F4.7).
 *
 * Unit model (F4.1, finding C4): chapters that share one audio file form one
 * download unit ([downloadUnits]); all rows of a unit share `local_path`, and
 * deletion, eviction and storage accounting work on DISTINCT paths - the old
 * per-row accounting counted a shared akniga file once per chapter.
 *
 * Persistence integrity (F1.4, finding C1): downloads only ensure a chapter
 * ROW exists (INSERT OR IGNORE). They never rewrite rows, so download state
 * cached by a details load can never be reset here.
 *
 * Deletion policy (F1.6/F4.4, finding H15): deleteDownload clears the download
 * flags but KEEPS the chapter rows and the book row, so cached metadata and
 * bookmarks survive. Files are removed only after the book's work ids finished
 * (bounded) and only after no row references them any more.
 */
@Singleton
class DownloadRepositoryImpl @Inject constructor(
    private val chapterDao: ChapterDao,
    private val bookDao: BookDao,
    private val settingsRepository: SettingsRepository,
    private val playbackSessionHolder: PlaybackSessionHolder,
    @ApplicationContext private val context: Context,
) : DownloadRepository {

    private val workManager: WorkManager get() = WorkManager.getInstance(context)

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
        // The chain starts at the first unit; the worker walks forward past
        // units that are already complete (F4.1). KEY_CHAIN = true (H13).
        val firstUnit = downloadUnits(chapters).firstOrNull() ?: return
        ChapterDownloadWorker.enqueueUnit(context, bookId, source.name, firstUnit.key, chain = true)
    }

    override suspend fun downloadChapter(chapter: Chapter) {
        chapterDao.insertOrIgnore(chapter.toEntity())
        // H13: a single-chapter download never chains. The unit key comes from
        // the STORED VISIBLE rows (F2's stale marker hides replaced ids), so
        // all chapters sharing the chapter's audio file download together
        // under one key (F4.1).
        val rows = chapterDao.getVisibleChapters(chapter.bookId, chapter.bookSource.name)
        val unit = downloadUnits(rows.map { it.toDomain() }).containing(chapter.id) ?: return
        ChapterDownloadWorker.enqueueUnit(
            context,
            chapter.bookId,
            chapter.bookSource.name,
            unit.key,
            chain = false,
        )
    }

    /**
     * F4.7 (finding M24): one SQL aggregate per book (counts) plus one row per
     * DISTINCT downloaded path; the file sizes - a file-system property - are
     * read on Dispatchers.IO, the whole list is emitted downstream unchanged
     * unless something actually changed.
     */
    override fun getDownloadedBooks(): Flow<List<DownloadedBook>> =
        combine(
            chapterDao.observeBookDownloadAggregates(),
            chapterDao.observeDownloadedDistinctPaths(),
        ) { aggregates, paths ->
            val pathsByBook = paths.groupBy { it.bookSource to it.bookId }
            aggregates.map { aggregate ->
                val bookPaths = pathsByBook[aggregate.book.source to aggregate.book.id].orEmpty()
                DownloadedBook(
                    book = aggregate.book.toDomain(),
                    downloadedChapters = aggregate.downloadedChapters,
                    totalChapters = aggregate.totalChapters,
                    sizeBytes = bookPaths.sumOf { fileLength(it.localPath) },
                    isPinned = aggregate.book.isPinned,
                )
            }
        }.flowOn(Dispatchers.IO).distinctUntilChanged()

    /**
     * F4.3 (finding A31): observes the root download tag and maps every
     * active work item to its book through the per-book tag that includes the
     * source. A book shows RUNNING progress first, then queued work, then a
     * FAILED chain (the worker's output carries the failed unit key).
     */
    override fun observeActiveDownloadWork(): Flow<List<DownloadWorkUi>> =
        workManager.getWorkInfosByTagFlow(ChapterDownloadWorker.WORK_TAG_ROOT)
            .map { infos -> infos.mapNotNull { it.workKey() } }
            .map { keys -> keys.distinct().mapNotNull { buildWorkUi(it) } }
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()

    private data class WorkKey(val bookId: String, val source: String)

    /** Parses the source-scoped per-book tag `download:<source>:<bookId>` (F4.3). */
    private fun WorkInfo.workKey(): WorkKey? {
        val tag = tags.firstOrNull { it.startsWith(ChapterDownloadWorker.WORK_TAG_ROOT + ":") }
            ?: return null
        val parts = tag.removePrefix(ChapterDownloadWorker.WORK_TAG_ROOT + ":").split(':', limit = 2)
        if (parts.size != 2) return null
        return WorkKey(bookId = parts[1], source = parts[0])
    }

    private suspend fun buildWorkUi(key: WorkKey): DownloadWorkUi? {
        val tag = ChapterDownloadWorker.workTag(key.bookId, key.source)
        val infos = catching { workManager.getWorkInfosByTag(tag).get() }.getOrDefault(emptyList())
        if (infos.isEmpty()) return null
        val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        val queued = infos.firstOrNull { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        val failed = infos.firstOrNull { it.state == WorkInfo.State.FAILED }
        return when {
            running != null -> DownloadWorkUi(
                bookId = key.bookId,
                source = BookSource.fromStored(key.source),
                book = bookDao.getById(key.bookId, key.source)?.toDomain(),
                progressPercent = running.progress.getInt(ChapterDownloadWorker.KEY_PROGRESS, -1)
                    .takeIf { it >= 0 },
                failed = false,
                failedUnitKey = null,
            )
            queued != null -> DownloadWorkUi(
                bookId = key.bookId,
                source = BookSource.fromStored(key.source),
                book = bookDao.getById(key.bookId, key.source)?.toDomain(),
                progressPercent = null,
                failed = false,
                failedUnitKey = null,
            )
            failed != null -> DownloadWorkUi(
                bookId = key.bookId,
                source = BookSource.fromStored(key.source),
                book = bookDao.getById(key.bookId, key.source)?.toDomain(),
                progressPercent = null,
                failed = true,
                failedUnitKey = failed.outputData.getString(ChapterDownloadWorker.KEY_UNIT_KEY),
            )
            else -> null
        }
    }

    /** F4.3 Retry: re-enqueue the failed unit and continue the chain from it. */
    override suspend fun retryUnit(bookId: String, source: BookSource, unitKey: String) {
        val rows = chapterDao.getVisibleChapters(bookId, source.name)
        val unit = downloadUnits(rows.map { it.toDomain() }).firstOrNull { it.key == unitKey }
            ?: return
        ChapterDownloadWorker.enqueueUnit(
            context,
            bookId,
            source.name,
            unit.key,
            chain = true,
            replace = true,
        )
    }

    override suspend fun cancelBook(bookId: String, source: BookSource) {
        // Both tags: the source-scoped tag of the F4.3 work and the legacy
        // `book:<id>` tag the pre-F4 chain used (F4.3/F4.4).
        catching { workManager.cancelAllWorkByTag(ChapterDownloadWorker.workTag(bookId, source.name)).await() }
        catching { workManager.cancelAllWorkByTag(ChapterDownloadWorker.bookTag(bookId)).await() }
    }

    /**
     * F4.4 (finding H15): cancel, then wait on the SPECIFIC work ids of both
     * tags (bounded) - WorkManager marks a worker CANCELLED before stopping
     * it, so a tag-level RUNNING check cannot see one that is mid-write; the
     * worker's own `isStopped` guards cover that window. Files go only after
     * no row references them.
     */
    override suspend fun deleteDownload(bookId: String, source: BookSource) = withContext(Dispatchers.IO) {
        val chapters = chapterDao.getChapters(bookId, source.name)
        // Distinct paths first (rows share unit files, F4.1): the deletion set
        // is what the rows reference, read BEFORE the flags are cleared.
        val paths = chapters.filter { it.isDownloaded }
            .mapNotNull { it.localPath }
            .distinct()
        cancelBook(bookId, source)
        awaitBookWorkFinished(bookId, source.name)

        // The rows survive with their download state cleared: the cached
        // chapter metadata backs Continue Listening progress and offline
        // detail views. Only the flags and files are gone.
        chapterDao.clearDownloadState(bookId, source.name)

        // After clearDownloadState no row references any path. The whole book
        // directory goes: this also clears files orphaned by the C1 bug (rows
        // gone, files left), which the reconciler otherwise re-verifies.
        catching {
            File(File(context.filesDir, "downloads"), "${source.name}/$bookId")
                .deleteRecursively()
        }
        paths.forEach { path -> catching { File(path).delete() } }
        // Book row intentionally kept so bookmarks survive download deletion
    }

    /**
     * Waits (bounded) until no work under either tag is ENQUEUED or RUNNING:
     * the SPECIFIC work ids are polled to a terminal state, re-polling for
     * chain members a running worker enqueued meanwhile. WorkManager marks a
     * cancelled worker CANCELLED (a finished state) before stopping it, so the
     * tag-level states alone cannot see one that is mid-write - that blind
     * spot is covered by the worker's own isStopped guards (F4.4).
     */
    private suspend fun awaitBookWorkFinished(bookId: String, source: String) {
        val deadline = android.os.SystemClock.elapsedRealtime() + RUNNING_WAIT_MS
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val unfinished = catching {
                (workManager.getWorkInfosByTag(ChapterDownloadWorker.workTag(bookId, source)).get() +
                    workManager.getWorkInfosByTag(ChapterDownloadWorker.bookTag(bookId)).get())
                    .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
                    .map { it.id }
            }.getOrDefault(emptyList())
            if (unfinished.isEmpty()) return
            unfinished.forEach { id ->
                // Bounded wait per id: ENQUEUED work ends at once (cancel
                // flips it to CANCELLED); a RUNNING worker reaches its next
                // isStopped check and reports a terminal state.
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    val info = catching { workManager.getWorkInfoById(id).get() }.getOrNull()
                    if (info == null || info.state.isFinished) break
                    delay(20)
                }
            }
        }
    }

    override suspend fun setPinned(bookId: String, source: BookSource, pinned: Boolean) {
        bookDao.setPinned(bookId, source.name, pinned)
    }

    /**
     * F4.5 (findings H15/A13): evict least-recently-used downloads beyond the
     * configured limit. Protected books - pinned, held by the playback
     * session, with queued or running work, or the run's trigger - are skipped;
     * the pass ends when only protected books remain (a book larger than the
     * limit is evicted once, never loops). Books are ordered by
     * `last_played_at` (F2.5), then by their earliest download.
     */
    override suspend fun enforceCacheLimit(triggerBookId: String?, triggerSource: BookSource?) =
        withContext(Dispatchers.IO) {
            val settings = settingsRepository.settings.first()
            val limit = settings.cacheLimitBytes
            if (!settings.autoCleanup) return@withContext

            val aggregates = chapterDao.observeBookDownloadAggregates().first()
            if (aggregates.isEmpty()) return@withContext
            val paths = chapterDao.observeDownloadedDistinctPaths().first()
            val pathsByBook = paths.groupBy { it.bookSource to it.bookId }

            data class Candidate(
                val bookId: String,
                val source: String,
                val sizeBytes: Long,
                val orderKey: Long,
            )

            val candidates = aggregates.map { aggregate ->
                val bookPaths = pathsByBook[aggregate.book.source to aggregate.book.id].orEmpty()
                Candidate(
                    bookId = aggregate.book.id,
                    source = aggregate.book.source,
                    sizeBytes = bookPaths.sumOf { fileLength(it.localPath) },
                    orderKey = aggregate.book.lastPlayedAt
                        ?: bookPaths.minOfOrNull { it.downloadedAt ?: 0L }
                        ?: 0L,
                )
            }
            var total = candidates.sumOf { it.sizeBytes }
            if (total <= limit) return@withContext

            val held = playbackSessionHolder.current.value
            candidates
                .sortedBy { it.orderKey }
                .forEach { candidate ->
                    if (total <= limit) return@withContext
                    if (aggregateIsPinned(candidate.bookId, candidate.source)) return@forEach
                    if (candidate.bookId == triggerBookId && candidate.source == triggerSource?.name) return@forEach
                    if (held?.bookId == candidate.bookId && held.source.name == candidate.source) return@forEach
                    if (hasActiveWork(candidate.bookId, candidate.source)) return@forEach

                    // Eviction is an automatic deleteDownload (F1.6 semantics):
                    // the flags go, the rows stay, the book's files go.
                    chapterDao.clearDownloadState(candidate.bookId, candidate.source)
                    catching {
                        File(File(context.filesDir, "downloads"), "${candidate.source}/${candidate.bookId}")
                            .deleteRecursively()
                    }
                    total -= candidate.sizeBytes
                }
        }

    private suspend fun aggregateIsPinned(bookId: String, source: String): Boolean {
        val book = bookDao.getById(bookId, source) ?: return false
        return book.isPinned
    }

    /** Books with queued or running download work are never evicted (A13). */
    private fun hasActiveWork(bookId: String, source: String): Boolean = catching {
        (workManager.getWorkInfosByTag(ChapterDownloadWorker.workTag(bookId, source)).get() +
            workManager.getWorkInfosByTag(ChapterDownloadWorker.bookTag(bookId)).get())
            .any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
    }.getOrDefault(false)

    override fun getCacheStats(): Flow<CacheStats> =
        combine(
            chapterDao.observeAllDistinctPaths(),
            chapterDao.observeDownloadedBookCount(),
            settingsRepository.settings,
        ) { paths, bookCount, settings ->
            CacheStats(
                usedBytes = paths.sumOf { fileLength(it) },
                limitBytes = settings.cacheLimitBytes,
                bookCount = bookCount,
            )
        }.flowOn(Dispatchers.IO).distinctUntilChanged()

    private fun fileLength(path: String): Long =
        catching { File(path).length() }.getOrDefault(0L)

    private companion object {
        /** Bounded wait for cancelled-but-running workers to notice their stop. */
        const val RUNNING_WAIT_MS = 5_000L
    }
}
