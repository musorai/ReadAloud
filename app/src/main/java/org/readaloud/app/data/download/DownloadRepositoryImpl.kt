// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
import org.readaloud.app.domain.model.EntitlementPolicy
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.service.PlaybackSessionHolder
import org.readaloud.app.util.catching
import java.io.File

internal fun downloadSourceFromStored(value: String?): BookSource? =
    value?.let { BookSource.fromStoredOrNull(it) }

/**
 * Deletes only files owned by downloaded chapter rows and direct `.part` staging files.
 * Returns the row-accounted bytes whose deletion actually succeeded; staging bytes are not
 * included because cache totals never included them. An unreferenced sibling keeps the parent
 * alive, and a non-empty directory at a referenced path is a failed deletion, never recursion.
 */
internal fun deleteAudioDownloadFiles(bookDir: File, paths: Collection<String>): Long {
    var removedBytes = 0L
    paths.distinct().forEach { path ->
        val file = File(path)
        val size = catching { file.length() }.getOrDefault(0L)
        val removed = catching { file.delete() }.getOrDefault(false)
        if (removed) removedBytes += size
    }
    catching {
        bookDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".part") }
            .forEach { file -> catching { file.delete() } }
    }
    // File.delete() on a directory succeeds only when it is empty: siblings are never swept.
    catching { bookDir.delete() }
    return removedBytes
}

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
    private val downloadLocks: DownloadLocks,
    private val playbackRepository: org.readaloud.app.domain.repository.PlaybackRepository,
    private val litresBookRepository: org.readaloud.app.data.repository.LitresBookRepository,
    private val litresSessionBootstrap: org.readaloud.app.data.remote.litres.LitresSessionBootstrap,
    private val youtubeBookRepository: org.readaloud.app.data.repository.YouTubeBookRepository,
    @ApplicationContext private val context: Context,
) : DownloadRepository {

    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    override suspend fun downloadBook(
        bookId: String,
        source: BookSource,
        chapters: List<Chapter>,
        copyAfter: Boolean,
    ) {
        // LIBRO_FM entry path (LIBROFM provider design 6/9, plan L3.1/P3):
        // BEFORE the empty check and ALL inserts - the generic path persists
        // every supplied chapter, and librofm rows exist only once their
        // local audio does (the row-existence invariant). The worker owns
        // the whole pipeline (manifest -> ZIP -> rows); copyAfter is not
        // offered for this source (decision 2.3: copy is explicit,
        // downloaded-only - the detail button gates it separately).
        if (source == BookSource.LIBRO_FM) {
            LibroFmDownloadWorker.enqueue(
                context, bookId, wifiOnly = settingsRepository.settings.first().downloadWifiOnly,
            )
            return
        }
        // LITRES fresh-tier gate (plan LI5.2, the review's blocker fix):
        // BEFORE any row insert - the entitlement is re-verified live (the
        // bootstrap restores the session in this process; the fresh
        // details re-enter the entitled tier or refuse). Unentitled books
        // enqueue nothing and insert no rows.
        var effectiveChapters = chapters
        if (source == BookSource.LITRES) {
            litresSessionBootstrap.awaitReady()
            val fresh = litresBookRepository.getBookDetails(bookId, BookSource.LITRES)
            if (!EntitlementPolicy.litresFullAudioAllowed(fresh)) return
            effectiveChapters = fresh.chapters
        }
        var effectiveCopyAfter = copyAfter
        if (source == BookSource.YOUTUBE) {
            // Fresh-tier gate (Litres pattern): only a live detail load that verified
            // progressive M4A availability may enqueue YouTube rows/units.
            val fresh = catching { youtubeBookRepository.getBookDetails(bookId, BookSource.YOUTUBE) }.getOrNull() ?: return
            if (fresh.fromCache || fresh.chapters.isEmpty()) return
            effectiveChapters = fresh.chapters
            // Copy after download must ALSO pass the separate YouTube->ABS opt-in gate.
            if (effectiveCopyAfter && !settingsRepository.settings.first().youtubeCopyToServerEnabled) {
                effectiveCopyAfter = false
            }
        }
        // A copy-after request cannot smuggle a locked row or Yandex preview
        // past the copy gate; the worker independently re-verifies fresh access.
        if (effectiveCopyAfter && effectiveChapters.any { !EntitlementPolicy.isDownloadEligible(it) }) {
            effectiveCopyAfter = false
        }
        if (effectiveChapters.isEmpty()) return
        // Rows only, never rewrites: an existing row keeps its state (the
        // book's chapters come from the persisted details, so they exist).
        effectiveChapters.forEach { chapter -> chapterDao.insertOrIgnore(chapter.toEntity()) }
        // Server-cached books are pinned by default (settled decision): auto-
        // cleanup must not evict what the user explicitly cached from their
        // server. The size limit keeps applying to everything else.
        if (source == BookSource.ABS_SERVER) {
            bookDao.setPinned(bookId, source.name, true)
        }
        // Entitlement gate (Yandex plan Y2.6/R2): locked chapters are never
        // enqueueable - units form from the current session's playable set.
        // All rows still persist (locked rows render the boundary in the UI).
        val firstUnit = downloadUnits(effectiveChapters.filter(EntitlementPolicy::isDownloadEligible)).firstOrNull() ?: return
        // The chain starts at the first unit; the worker walks forward past
        // units that are already complete (F4.1). KEY_CHAIN = true (H13).
        ChapterDownloadWorker.enqueueUnit(
            context, bookId, source.name, firstUnit.key, chain = true, copyAfter = effectiveCopyAfter,
            wifiOnly = settingsRepository.settings.first().downloadWifiOnly,
        )
    }

    override suspend fun downloadChapter(chapter: Chapter) {
        // LIBRO_FM is whole-book only (plan L3.1/P3): per-chapter downloads
        // would persist audio-less rows (the row-existence invariant).
        if (chapter.bookSource == BookSource.LIBRO_FM) return
        // Locked rows and capped Yandex previews are never enqueueable.
        if (!EntitlementPolicy.isDownloadEligible(chapter)) return
        // LITRES fresh-tier gate (plan LI5.2): the chapter enqueue verifies
        // the live entitlement before the row insert.
        if (chapter.bookSource == BookSource.LITRES) {
            litresSessionBootstrap.awaitReady()
            val fresh = litresBookRepository.getBookDetails(chapter.bookId, BookSource.LITRES)
            if (!EntitlementPolicy.litresFullAudioAllowed(fresh)) return
        }
        if (chapter.bookSource == BookSource.YOUTUBE) {
            val fresh = catching { youtubeBookRepository.getBookDetails(chapter.bookId, BookSource.YOUTUBE) }.getOrNull() ?: return
            val freshChapter = fresh.chapters.firstOrNull { it.id == chapter.id && !it.locked && it.audioUrl.isNotBlank() } ?: return
            chapterDao.insertOrIgnore(freshChapter.toEntity())
            val rows = chapterDao.getVisibleChapters(freshChapter.bookId, freshChapter.bookSource.name)
            val unit = downloadUnits(rows.map { it.toDomain() }).containing(freshChapter.id) ?: return
            ChapterDownloadWorker.enqueueUnit(
                context, freshChapter.bookId, freshChapter.bookSource.name, unit.key, chain = false,
                wifiOnly = settingsRepository.settings.first().downloadWifiOnly,
            )
            return
        }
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
            wifiOnly = settingsRepository.settings.first().downloadWifiOnly,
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
        val source = downloadSourceFromStored(key.source) ?: return null
        val tag = ChapterDownloadWorker.workTag(key.bookId, source.name)
        val infos = catching { workManager.getWorkInfosByTag(tag).get() }.getOrDefault(emptyList())
        if (infos.isEmpty()) return null
        val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        val queued = infos.firstOrNull { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        val failed = infos.firstOrNull { it.state == WorkInfo.State.FAILED }
        return when {
            running != null -> DownloadWorkUi(
                bookId = key.bookId,
                source = source,
                book = bookDao.getById(key.bookId, source.name)?.toDomain(),
                progressPercent = running.progress.getInt(ChapterDownloadWorker.KEY_PROGRESS, -1)
                    .takeIf { it >= 0 },
                failed = false,
                failedUnitKey = null,
                failedChain = false,
            )
            queued != null -> DownloadWorkUi(
                bookId = key.bookId,
                source = source,
                book = bookDao.getById(key.bookId, source.name)?.toDomain(),
                progressPercent = null,
                failed = false,
                failedUnitKey = null,
                failedChain = false,
            )
            failed != null -> DownloadWorkUi(
                bookId = key.bookId,
                source = source,
                book = bookDao.getById(key.bookId, source.name)?.toDomain(),
                progressPercent = null,
                failed = true,
                failedUnitKey = failed.outputData.getString(ChapterDownloadWorker.KEY_UNIT_KEY),
                failedChain = failed.outputData.getBoolean(ChapterDownloadWorker.KEY_CHAIN, false),
                failureKind = failed.outputData.getString(ChapterDownloadWorker.KEY_FAILURE_KIND)
                    ?: when {
                        failed.outputData.getBoolean(LibroFmDownloadWorker.KEY_SESSION_EXPIRED, false) ->
                            LibroFmDownloadWorker.FAILURE_KIND_SESSION_EXPIRED
                        failed.outputData.getString(LibroFmDownloadWorker.KEY_FAILED) != null ->
                            LibroFmDownloadWorker.FAILURE_KIND_DOWNLOAD_FAILED
                        else -> null
                    },
            )
            else -> null
        }
    }

    /** F4.3 Retry: re-enqueue the failed unit with the shape the failure carried
     *  (minor 2): a single-chapter failure stays single, a book chain continues. */
    override suspend fun retryUnit(bookId: String, source: BookSource, unitKey: String, chain: Boolean) {
        // LIBRO_FM retry (plan L3.1/P4): a PRE-COMMIT failure has no chapter
        // rows, so the generic unit lookup below would silently no-op. The
        // whole-book job re-enqueues with a fresh manifest (the signed URLs
        // are long expired) - REPLACE drops the dead attempt.
        if (source == BookSource.LIBRO_FM) {
            LibroFmDownloadWorker.enqueue(
                context, bookId, replaced = true,
                wifiOnly = settingsRepository.settings.first().downloadWifiOnly,
            )
            return
        }
        // LITRES fresh-tier gate (plan LI5.2): a Retry re-verifies the live
        // entitlement before the re-enqueue - a lapsed subscription never
        // re-downloads licensed audio.
        if (source == BookSource.LITRES) {
            litresSessionBootstrap.awaitReady()
            val fresh = litresBookRepository.getBookDetails(bookId, BookSource.LITRES)
            if (!EntitlementPolicy.litresFullAudioAllowed(fresh)) return
        }
        val rows = chapterDao.getVisibleChapters(bookId, source.name)
        val unit = downloadUnits(rows.map { it.toDomain() }).firstOrNull { it.key == unitKey }
            ?: return
        if (unit.chapters.any { !EntitlementPolicy.isDownloadEligible(it) }) return
        ChapterDownloadWorker.enqueueUnit(
            context,
            bookId,
            source.name,
            unit.key,
            chain = chain,
            replace = true,
            wifiOnly = settingsRepository.settings.first().downloadWifiOnly,
        )
    }

    override suspend fun cancelBook(bookId: String, source: BookSource) {
        // Source-scoped tags (`download:<source>:<id>` and `book:<source>:<id>`).
        catching { workManager.cancelAllWorkByTag(ChapterDownloadWorker.workTag(bookId, source.name)).await() }
        catching { workManager.cancelAllWorkByTag(ChapterDownloadWorker.bookTag(bookId, source.name)).await() }
        // Pre-upgrade in-flight jobs carry legacy `book:<id>`: NEVER
        // cancelAllWorkByTag on that unscoped tag (it would kill another
        // source's same-bookId legacy jobs). Filter each candidate to THIS
        // (bookId, source) and cancel matching legacy jobs individually.
        legacyDownloadWorkInfos(bookId, source.name).forEach { info ->
            catching { workManager.cancelWorkById(info.id).await() }
        }
        // Minor 1 (review on 2fe45e0): the prune is SCOPED to this book. A
        // global pruneWork() would wipe every other book's finished records -
        // cancelling book A must not remove book B's "Download failed" row
        // and its Retry. APPEND_OR_REPLACE with a no-op request deletes the
        // failed unique chain outright.
        pruneBookWork(bookId, source)
    }

    /**
     * Deletes the FAILED unique-work records of ONE book: each failed unit's
     * chain is replaced by a no-op [DownloadPruneWorker] request (no download
     * tags - invisible to the visible-state query; tagged [PRUNE_TAG] so a
     * later download of the same unit can REPLACE it - minor 2 of the
     * chain-cancel round).
     */
    private suspend fun pruneBookWork(bookId: String, source: BookSource) {
        catching {
            (workManager.getWorkInfosByTag(ChapterDownloadWorker.workTag(bookId, source.name)).get() +
                workManager.getWorkInfosByTag(ChapterDownloadWorker.bookTag(bookId, source.name)).get() +
                legacyDownloadWorkInfos(bookId, source.name))
                .distinctBy { it.id }
                .filter { it.state == WorkInfo.State.FAILED }
                .forEach { info ->
                    val unitKey = info.outputData.getString(ChapterDownloadWorker.KEY_UNIT_KEY)
                        ?: return@forEach
                    workManager.enqueueUniqueWork(
                        ChapterDownloadWorker.workName(bookId, source.name, unitKey),
                        ExistingWorkPolicy.APPEND_OR_REPLACE,
                        OneTimeWorkRequestBuilder<DownloadPruneWorker>()
                            .addTag(PRUNE_TAG)
                            // The prune waits for connectivity like any other
                            // book work: it is a trivial no-op, and keeping it
                            // PENDING for a moment is what lets a following
                            // enqueueUnit REPLACE it with the real download
                            // (minor 2 of the chain-cancel round).
                            .setConstraints(
                                Constraints.Builder()
                                    .setRequiredNetworkType(NetworkType.CONNECTED)
                                    .build(),
                            )
                            .build(),
                    )
                }
        }
    }

    /**
     * F4.4 (finding H15) + Major-1 (review on 2fe45e0): cancel, then clear
     * the rows and remove the files under the per-book [DownloadLocks] lock,
     * with a SECOND awaited cancel INSIDE the lock. WorkManager serializes
     * its operations, so this second cancel lands after any chain member the
     * worker's finalize section enqueued while holding this lock (its enqueue
     * is awaited) - an escaping enqueue cannot survive the delete and start
     * downloading into the removed book. Cancelling also sets isStopped for a
     * RUNNING worker BEFORE the lock is taken, so the finalize section that
     * acquires the lock afterwards declines to write.
     */
    override suspend fun deleteDownload(bookId: String, source: BookSource) = withContext<Unit>(Dispatchers.IO) {
        val chapters = chapterDao.getChapters(bookId, source.name)
        // Distinct paths first (rows share unit files, F4.1): the deletion set
        // is what the rows reference, read BEFORE the flags are cleared.
        val paths = chapters.filter { it.isDownloaded }
            .mapNotNull { it.localPath }
            .distinct()
        cancelBook(bookId, source)
        if (source == BookSource.LIBRO_FM) {
            // LIBROFM row-existence invariant (design 6, plan L3.5): rows
            // exist only while their local audio does - the deletion deletes
            // rows + chapter-scoped progress + files (NOT clearDownloadState,
            // which the other sources use to keep rows for offline metadata).
            downloadLocks.forBook(bookId, source.name).withLock {
                cancelBook(bookId, source)
                chapterDao.deleteForBook(bookId, source.name)
                playbackRepository.clearPosition(bookId, source)
                deleteAudioDownloadFiles(
                    File(File(context.filesDir, "downloads"), "${source.name}/$bookId"),
                    paths,
                )
            }
            return@withContext
        }
        downloadLocks.forBook(bookId, source.name).withLock {
            // The second cancel, under the lock (Major-1): ordered after the
            // worker's awaited chain enqueue by WorkManager's operation queue.
            cancelBook(bookId, source)
            // The rows survive with their download state cleared: the cached
            // chapter metadata backs Continue Listening progress and offline
            // detail views. Only the flags and files are gone.
            chapterDao.clearDownloadState(bookId, source.name)
            // Only chapter-owned files and staging parts are removed. Orphans and
            // unrelated siblings are left for their owner; the parent goes only
            // when it is already empty.
            deleteAudioDownloadFiles(
                File(File(context.filesDir, "downloads"), "${source.name}/$bookId"),
                paths,
            )
        }
        // Book row intentionally kept so bookmarks survive download deletion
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
                    // the flags go, the rows stay, the book's files go - under
                    // the per-book lock, paired with the worker's finalize
                    // section (M3), with the same second awaited cancel inside
                    // the lock (Major-1) so an escaping chain enqueue cannot
                    // survive the eviction.
                    val source = downloadSourceFromStored(candidate.source) ?: return@forEach
                    val ownedPaths = pathsByBook[candidate.source to candidate.bookId].orEmpty().map { it.localPath }
                    val removedBytes = downloadLocks.forBook(candidate.bookId, source.name).withLock {
                        cancelBook(candidate.bookId, source)
                        if (source == BookSource.LIBRO_FM) {
                            // LIBROFM row-existence invariant (plan L3.5/P5):
                            // eviction deletes rows + progress like an explicit
                            // delete - empty-URL rows never survive their audio.
                            chapterDao.deleteForBook(candidate.bookId, source.name)
                            playbackRepository.clearPosition(candidate.bookId, source)
                        } else {
                            chapterDao.clearDownloadState(candidate.bookId, source.name)
                        }
                        deleteAudioDownloadFiles(
                            File(File(context.filesDir, "downloads"), "${source.name}/${candidate.bookId}"),
                            ownedPaths,
                        )
                    }
                    total -= removedBytes
                }
        }

    private suspend fun aggregateIsPinned(bookId: String, source: String): Boolean {
        val book = bookDao.getById(bookId, source) ?: return false
        return book.isPinned
    }

    /** Books with queued or running download work are never evicted (A13).
     *  Defaults to TRUE on a query error: eviction must fail safe and skip. */
    private fun hasActiveWork(bookId: String, source: String): Boolean = catching {
        (workManager.getWorkInfosByTag(ChapterDownloadWorker.workTag(bookId, source)).get() +
            workManager.getWorkInfosByTag(ChapterDownloadWorker.bookTag(bookId, source)).get() +
            legacyDownloadWorkInfos(bookId, source))
            .distinctBy { it.id }
            .any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
    }.getOrDefault(true)

    /**
     * Pre-upgrade `book:<bookId>`-tagged work belonging to THIS `(bookId, source)`
     * ONLY. Another source's legacy jobs are never returned, so they are never
     * cancelled, pruned or counted as active downloads of this book.
     *
     * WorkManager 2.12's `WorkInfo` has NO public `inputData` getter (`javap`
     * verified: id/state/tags/outputData/progress only), so inputData cannot be
     * read off `WorkInfo`. Pre-upgrade jobs enqueued since F4.3 carry BOTH
     * `book:<bookId>` (`legacyBookTag`) AND their source-scoped `workTag`
     * (`"download:<source>:<bookId>"`) in `WorkInfo.tags` — `tags` IS on
     * `WorkInfo`. The job's recorded source is derived ONLY from that tag
     * (`inputSource = source` iff the exact `workTag(bookId, source)` tag is
     * present, else null) and passed through [ChapterDownloadWorker.isLegacyDownloadForBook],
     * which refuses null/unknown sources. Never guesses a source: a legacy-only
     * job with no `workTag` of this source is left untouched rather than
     * risking cancelling another source's download.
     */
    private fun legacyDownloadWorkInfos(bookId: String, source: String): List<WorkInfo> = catching {
        workManager.getWorkInfosByTag(ChapterDownloadWorker.legacyBookTag(bookId)).get()
            .filter { info ->
                val hasMatchingSourceTag = info.tags.contains(ChapterDownloadWorker.workTag(bookId, source))
                ChapterDownloadWorker.isLegacyDownloadForBook(
                    inputBookId = bookId, // legacyBookTag(bookId) query already matched bookId
                    inputSource = if (hasMatchingSourceTag) source else null,
                    bookId = bookId,
                    source = source,
                )
            }
    }.getOrDefault(emptyList())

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

    companion object {
        /** The tag of a no-op prune request (minor 2): not a download tag, so
         *  the visible-state query never sees it, and enqueueUnit can tell a
         *  pending prune from a pending download. */
        const val PRUNE_TAG = "download-prune"
    }
}
