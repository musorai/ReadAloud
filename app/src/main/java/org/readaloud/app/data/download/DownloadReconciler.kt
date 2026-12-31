// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.util.catching
import java.io.IOException

/**
 * One-shot start-up reconciler (review remediation plan F4.6, decision D2,
 * findings A14/B13): repairs the state the C1 bug and interrupted downloads
 * left behind. Three rules per file under `downloads/{source}/{bookId}/`:
 *
 * - a file WITHOUT a flagged row is verified against the server's total size
 *   through a freshly resolved URL ([BookRepository.getBookDetails]): a size
 *   match re-links the file's unit rows, a definite mismatch deletes it, and
 *   when verification cannot run (offline, stale URL, server down, captive
 *   portal) the file is KEPT and the run is retried later (A14);
 * - a file with no chapter row at all is deleted (nothing can reference it);
 * - a flagged row whose file is missing (for example after a backup restore
 *   that excluded downloads, F9.1) has its flags cleared.
 *
 * The freed space is reported ONCE through [DownloadReconcileReporter], which
 * the Downloads screen surfaces. Until F4 part 2 (the Audiobookshelf package)
 * merges, ABS_SERVER files are never deleted or verified here - their rows
 * keep flags and files as they are; only the missing-file rule applies.
 */
@HiltWorker
class DownloadReconcilerWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val chapterDao: ChapterDao,
    private val bookRepository: BookRepository,
    private val okHttpClient: OkHttpClient,
    private val litresHttpClient: org.readaloud.app.data.remote.litres.LitresHttpClient,
    private val litresSessionBootstrap: org.readaloud.app.data.remote.litres.LitresSessionBootstrap,
    private val youtubeHttpClient: org.readaloud.app.data.remote.youtube.YouTubeHttpClient,
    private val reporter: DownloadReconcileReporter,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        reporter.beginRun()
        var freedBytes = 0L
        var unverified = false
        val root = File(applicationContext.filesDir, "downloads")

        for (sourceDir in root.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }) {
            val source = BookSource.entries.firstOrNull { it.name == sourceDir.name } ?: continue
            for (bookDir in sourceDir.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }) {
                if (isStopped) return@withContext finish(freedBytes, unverified)
                val outcome = reconcileBook(source, bookDir)
                freedBytes += outcome.first
                unverified = unverified || outcome.second
            }
        }

        // Flagged rows whose file is missing (for example after a backup
        // restore that excluded downloads, F9.1): the flags clear, the rows
        // stay. This runs over the DATABASE, not the directories: a book whose
        // downloads directory is gone entirely has flagged rows too.
        chapterDao.getDownloadedRows().forEach { row ->
            val path = row.localPath
            if (path == null || !File(path).exists()) {
                chapterDao.updateDownloadStatus(
                    chapterId = row.id,
                    bookId = row.bookId,
                    source = row.bookSource,
                    downloaded = false,
                    localPath = null,
                    timestamp = 0L,
                )
            }
        }
        finish(freedBytes, unverified)
    }

    private fun finish(freedBytes: Long, unverified: Boolean): Result {
        reporter.report(freedBytes)
        return if (unverified && runAttemptCount < MAX_ATTEMPTS) {
            // Some files could not be verified (server down, stale URL):
            // WorkManager retries them while the CONNECTED constraint holds.
            Result.retry()
        } else {
            Result.success(workDataOf(KEY_FREED_BYTES to freedBytes))
        }
    }

    /** @return freed bytes and whether any file was kept for a later verification attempt. */
    private suspend fun reconcileBook(source: BookSource, bookDir: File): Pair<Long, Boolean> {
        // A re-scan may have hidden downloaded rows behind stale markers (F2):
        // move their file links to the visible rows that describe the same
        // chapter (position AND title) before anything else, so the visible
        // listing sees its files and the passes below judge current state.
        chapterDao.reattachStaleDownloadLinks(bookDir.name, source.name)
        var freed = 0L
        var unverified = false
        // A MUTABLE snapshot (minor 1): every re-link updates it, so a later
        // file of the same unit is judged by post-re-link state - with the
        // C1-era legacy copies (c1.mp3..cN.mp3) the first verified file
        // re-links all rows and the N-1 remaining copies are recognised as
        // unreferenced duplicates and deleted without a second verification.
        val rows = chapterDao.getChapters(bookDir.name, source.name).toMutableList()
        var fresh: BookDetails? = null
        var freshFailed = false

        suspend fun freshDetails(): BookDetails? {
            if (fresh != null) return fresh
            if (freshFailed) return null
            // catching {} (rule 0.2): a plain failure is captured, the
            // caller's cancellation is rethrown (A14).
            catching { bookRepository.getBookDetails(bookDir.name, source) }
                .onSuccess { details -> fresh = details }
                .onFailure { freshFailed = true }
            return fresh
        }

        for (file in bookDir.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }) {
            if (isStopped) return freed to unverified
            // A `.part` file is the resume state of a unit the download worker
            // will finish; it is never reconciled here.
            if (file.name.endsWith(PART_SUFFIX)) continue
            // This worker owns audio downloads only; never treat an arbitrary
            // sibling in shared storage as an orphan audio file.
            if (file.extension.lowercase() !in AUDIO_EXTENSIONS) continue
            if (file.length() == 0L) {
                file.delete()
                continue
            }
            if (source == BookSource.ABS_SERVER) {
                // TODO(F4 part 2, Audiobookshelf package): ABS orphan
                // verification needs the F3 client surfaces (host-scoped URLs,
                // auth). Until that package merges, ABS files are kept and
                // only the missing-file rule below applies.
                continue
            }
            val stem = file.nameWithoutExtension
            val row = rows.firstOrNull { it.id == stem }
            if (row == null) {
                // No chapter row references this file by id or path: delete.
                if (rows.none { it.localPath == file.absolutePath }) {
                    freed += deleteReconciledFile(file)
                }
                continue
            }
            // Already linked: some flagged row points at THIS file.
            if (rows.any { it.isDownloaded && it.localPath == file.absolutePath }) continue
            if (row.isStale) {
                // The stem row is HIDDEN (kept by the re-cache only when
                // downloaded). An unflagged stale row can never own the file
                // again and nothing visible can re-link to it: treat the file
                // like a no-row file (minor 4) instead of keeping it forever
                // with retries.
                freed += deleteReconciledFile(file)
                continue
            }
            val unitRows = rows.filter { it.audioUrl == row.audioUrl }
            if (unitRows.isNotEmpty() && unitRows.all { it.isDownloaded }) {
                // Every row of the unit is flagged to another file: this one
                // is an unreferenced leftover copy.
                freed += deleteReconciledFile(file)
                continue
            }
            val details = freshDetails()
            if (details == null || details.fromCache) {
                // M2: the router answers ANY online failure with cached
                // details flagged fromCache - the stored URL inside them is
                // NOT freshly resolved, so a size check against it could
                // delete a good file. Verification cannot run: keep (A14).
                unverified = true
                continue
            }
            val freshChapter = details.chapters.firstOrNull { it.id == stem }
            if (freshChapter == null) {
                // The chapter left the listing: no fresh URL to verify
                // against. Keep the file.
                unverified = true
                continue
            }
            // LITRES (plan LI5.3, review finding 10): the reconciler's
            // ranged probe must never become an unentitled audio probe. A
            // signed-in, currently-entitled book verifies through the
            // Litres media client (the link URL resolves + session-id);
            // anything else SKIPS remote verification and keeps the file
            // (durable offline ownership, decision 2.5).
            // The repository contract guarantees `freshChapter` exists only
            // for an ENTITLED load (unentitled details carry no chapter
            // rows) - so this verify is entitlement-backed by construction,
            // and the Litres media client resolves the link URL with the
            // session credential. Never an unentitled audio probe.
            val total = when (details.book.source) {
                BookSource.LITRES ->
                    verifyRemoteTotal(freshChapter.audioUrl, litresClient = litresHttpClient.mediaClient)
                BookSource.YOUTUBE ->
                    verifyRemoteTotal(freshChapter.audioUrl, youtubeHttpClient.mediaClient)
                else -> verifyRemoteTotal(freshChapter.audioUrl)
            }
            if (total == null) {
                // Verification cannot run (offline, server down, captive
                // portal, or the Litres entitlement gate): keep the file and
                // retry later (A14).
                unverified = true
                continue
            }
            if (total == file.length()) {
                // Definite match: re-link the unit's unflagged rows, in the
                // database AND in the snapshot (minor 1).
                val now = System.currentTimeMillis()
                unitRows.filter { !it.isDownloaded }.forEach { linked ->
                    chapterDao.updateDownloadStatus(
                        chapterId = linked.id,
                        bookId = linked.bookId,
                        source = linked.bookSource,
                        downloaded = true,
                        localPath = file.absolutePath,
                        timestamp = now,
                    )
                    val index = rows.indexOfFirst { it.id == linked.id }
                    if (index >= 0) {
                        rows[index] = rows[index].copy(
                            isDownloaded = true,
                            localPath = file.absolutePath,
                            downloadedAt = now,
                        )
                    }
                }
            } else {
                // Definite mismatch: the file is not what the server serves.
                freed += deleteReconciledFile(file)
            }
        }
        return freed to unverified
    }

    private fun deleteReconciledFile(file: File): Long {
        val size = file.length()
        return if (catching { file.delete() }.getOrDefault(false)) size else 0L
    }

    /**
     * The server's total size for [url]: a ranged GET, answered by 206's
     * Content-Range total or 200's Content-Length. Null when verification
     * cannot run: any IO failure, a non-2xx answer (stale URL, server down)
     * or an HTML answer (captive portal).
     */
    private fun verifyRemoteTotal(url: String, litresClient: OkHttpClient? = null): Long? = try {
        val client = litresClient ?: okHttpClient
        client.newCall(
            Request.Builder().url(url).header("Range", "bytes=0-0").build(),
        ).execute().use { response ->
            val contentType = response.header("Content-Type")
            if (contentType?.contains("text/html", ignoreCase = true) == true) {
                return null
            }
            when (response.code) {
                // 206's Content-Length is the CHUNK length, never the total:
                // only the Content-Range total says how big the file is.
                206 -> contentRangeTotal(response.header("Content-Range"))
                200 -> response.body?.contentLength()?.takeIf { it > 0 }
                else -> null
            }
        }
    } catch (e: IOException) {
        null
    }

    /** The total after the slash of a Content-Range header: both the star-slash
     * form (`bytes *-slash-total`, the 416 answer) and the ranged form
     * (`bytes start-end-slash-total`, a 206). Null when absent/unparseable. */
    private fun contentRangeTotal(header: String?): Long? =
        header?.substringAfterLast('/')?.trim()?.toLongOrNull()

    companion object {
        const val UNIQUE_WORK_NAME = "download-reconcile"
        const val KEY_FREED_BYTES = "reconciled_freed_bytes"
        private const val PART_SUFFIX = ".part"
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "m4b", "aac", "ogg", "opus", "flac", "wav", "webm")
        private const val MAX_ATTEMPTS = 3

        /**
         * Schedules the one-off start-up run (F4.6): network-constrained, so
         * it waits for connectivity instead of failing offline. REPLACE so
         * every app start gets a fresh run and no stale result is reported.
         * Best-effort: a WorkManager-less environment (tests, early start)
         * must never crash startup.
         */
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<DownloadReconcilerWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            catching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
            }
        }
    }
}

/**
 * The freed-space report of the latest reconciler run (F4.6): null until a run
 * freed something, consumed once by the Downloads screen. `beginRun` clears at
 * the start of each run, so a report is shown at most once per run.
 */
@Singleton
class DownloadReconcileReporter @Inject constructor() {
    private val _freedBytes = MutableStateFlow<Long?>(null)
    val freedBytes: StateFlow<Long?> = _freedBytes.asStateFlow()

    fun beginRun() {
        _freedBytes.value = null
    }

    fun report(bytes: Long) {
        if (bytes > 0) _freedBytes.value = bytes
    }

    /** Reads and clears the pending report. */
    fun consume(): Long? {
        val value = _freedBytes.value
        _freedBytes.value = null
        return value
    }
}
