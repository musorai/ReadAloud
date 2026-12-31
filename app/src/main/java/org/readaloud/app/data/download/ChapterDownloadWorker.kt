// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import org.readaloud.app.R
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.domain.model.ServerCopy
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.util.catching
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/**
 * Downloads one UNIT per work item (review remediation plan F4.1, finding C4).
 *
 * A unit is the group of chapters that share one audio file ([downloadUnits]):
 * akniga serves one multi-hour MP3 per book with chapters as time offsets, so
 * per-chapter work items fetched the same file N times and counted its size N
 * times in every storage total. Work input carries only the STABLE unit key
 * (the lowest chapter id of the shared-file group, never the URL - Knigavuhe
 * rotates its URLs, ABS URLs follow the base URL); the worker re-derives the
 * unit from the stored rows, so a rotated URL survives a re-enqueue.
 *
 * Files live in app-private storage under `filesDir/downloads/{source}/{bookId}/`:
 * the finished unit is `{unitKey}.{extension}` (URL path, else Content-Type);
 * the download itself is written to `{unitKey}.part` and renamed atomically on
 * completion (F4.2), so an interrupted attempt never leaves a half file that
 * looks complete. Range resume happens only from the `.part` file. Legacy
 * `<chapterId>.mp3` files from before the units change stay readable: the rows
 * carry their `local_path`, and the F4.6 reconciler repairs them.
 *
 * Correctness details (F4.2, findings H13/M19/M23/A10):
 * - H13: a `KEY_CHAIN` flag, true only when [DownloadRepository.downloadBook]
 *   started the download. A single-chapter download never chains into the rest
 *   of the book.
 * - M19: every request runs under a `NetworkType.CONNECTED` constraint.
 * - M23: progress is throttled to about one update per second.
 * - A 416 whose Content-Range total equals the local file length marks the
 *   unit downloaded and continues the chain (the F1.5/H14 recovery path for
 *   users whose rows the C1 bug destroyed while files survived); any other
 *   416 restarts from scratch inside the same doWork - never a self-REPLACE
 *   re-enqueue.
 * - 206 responses must carry a Content-Range that starts exactly where the
 *   resume was requested; anything else restarts without a Range.
 * - `text/html` answers (captive portals) are rejected before the body is
 *   read and treated as transient.
 * - Long units run with a `dataSync` foreground ([DownloadForegroundStarter]);
 *   a restricted launch falls back to a plain worker.
 * - A stopped worker ([isStopped]) creates no directories, writes no files and
 *   enqueues no chain: a cancelled worker must not re-create a book directory
 *   that [DownloadRepository.deleteDownload] just removed (F4.4, H15).
 */
@HiltWorker
class ChapterDownloadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val chapterDao: ChapterDao,
    private val bookDao: org.readaloud.app.data.local.db.dao.BookDao,
    private val settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
    private val serverCopyRepository: org.readaloud.app.domain.repository.ServerCopyRepository,
    @org.readaloud.app.di.DownloadQualified private val okHttpClient: OkHttpClient,
    private val absTokenHolder: org.readaloud.app.data.remote.abs.AbsTokenHolder,
    private val absHostHolder: org.readaloud.app.data.remote.abs.AbsHostHolder,
    private val absSessionBootstrap: org.readaloud.app.data.remote.abs.AbsSessionBootstrap,
    private val knigavuheBookRepository: org.readaloud.app.data.repository.KnigavuheBookRepository,
    private val yandexBookRepository: org.readaloud.app.data.repository.YandexBookRepository,
    private val litresBookRepository: org.readaloud.app.data.repository.LitresBookRepository,
    private val litresHttpClient: org.readaloud.app.data.remote.litres.LitresHttpClient,
    private val youtubeHttpClient: org.readaloud.app.data.remote.youtube.YouTubeHttpClient,
    private val downloadRepository: DownloadRepository,
    private val downloadLocks: DownloadLocks,
    private val foregroundStarter: DownloadForegroundStarter,
) : CoroutineWorker(appContext, workerParams) {

    /** Outcome of [fetchUnitToFile]: finished work, or how to fail. */
    private enum class FetchResult {
        /** The unit file is complete on disk (written or already there). */
        DOWNLOADED,
        /** The worker was stopped mid-download; give up quietly. */
        STOPPED,
        /** Deterministic failure (4xx): retrying will not fix it. */
        FAIL,
        /** Transient failure: honour the WorkManager retry policy. */
        RETRY,
    }

    private data class FetchOutcome(
        val result: FetchResult,
        val contentType: String?,
        /** LI5.2: the Litres entitlement boundary kind (session-expired /
         *  not-entitled) - the caller turns it into the failure output. */
        val failureKind: String? = null,
    )

    private var lastProgressAt = 0L

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val bookId = inputData.getString(KEY_BOOK_ID) ?: return@withContext failure(null, chain = false, message = "no book id")
        val source = inputData.getString(KEY_SOURCE) ?: return@withContext failure(null, chain = false, message = "no source")
        val unitKey = inputData.getString(KEY_UNIT_KEY) ?: return@withContext failure(null, chain = false, message = "no unit key")
        val chain = inputData.getBoolean(KEY_CHAIN, false)
        val copyAfter = inputData.getBoolean(KEY_COPY_AFTER, false)
        if (isStopped) return@withContext Result.success()

        // F3.1 (H10): a worker can run in a process where no UI ever restored
        // the session; restore token/host/storage migrations before the first
        // request. No-op after the first call in the process.
        absSessionBootstrap.awaitReady()

        // Every unit asks for the dataSync foreground (F4.2): the size is
        // unknown before the response headers arrive, and an akniga unit is
        // one multi-hour file that looks like any other URL - so the ask is
        // unconditional and cheap when refused (the restricted-launch
        // fallback below keeps the download running as a plain worker).
        foregroundStarter.start(this@ChapterDownloadWorker, foregroundInfo())

        // A re-scan may have hidden downloaded rows behind stale markers (F2):
        // re-attach their file links to the visible rows that describe the
        // same chapter, so neither the done-check nor the storage totals are
        // fooled into re-downloading what is already on disk.
        chapterDao.reattachStaleDownloadLinks(bookId, source)

        // Units are built from the VISIBLE rows (the current listing): the
        // unit key must be stable across re-scans, and stale rows describe
        // chapters that are no longer shown.
        val rows = chapterDao.getVisibleChapters(bookId, source)
        val rowById = rows.associateBy { it.id }
        val unit = downloadUnits(rows.map { it.toDomain() }).firstOrNull { it.key == unitKey }
            ?: return@withContext Result.success()
        val unitRows = unit.chapters.mapNotNull { rowById[it.id] }
        // Entitlement assert (Yandex plan Y2.6/R2, defense in depth): a unit
        // containing locked rows is never downloaded even if it was enqueued
        // with stale inputs.
        if (unitRows.any { it.locked }) return@withContext Result.failure()
        val bookLock = downloadLocks.forBook(bookId, source)

        // Already downloaded: every visible row of the unit flagged with a
        // file that is still on disk (rows of one unit may still point at
        // legacy copies). Under the book lock: the finalize section and its
        // chain enqueue run to completion inside it, and the deleter's SECOND
        // cancel (submitted inside its own lock section, after this one
        // releases) is serialized AFTER the awaited enqueue by WorkManager -
        // so a chain member that passed the isStopped check cannot escape a
        // delete or an eviction.
        val allDone = unitRows.isNotEmpty() && unitRows.all { row ->
            row.isDownloaded && row.localPath?.let { path ->
                File(path).exists() && File(path).length() > 0
            } == true
        }
        if (allDone) {
            return@withContext bookLock.withLock {
                downloadRepository.enforceCacheLimit(triggerBookId = bookId, triggerSource = BookSource.fromStored(source))
                chainNext(bookId, source, unit.key, chain, copyAfter)
            }
        }

        val dir = File(applicationContext.filesDir, "downloads/$source/$bookId")
        if (isStopped) return@withContext Result.success()
        if (!dir.exists() && !dir.mkdirs()) return@withContext retryOrFail(unit.key, chain)

        val part = File(dir, "${org.readaloud.app.data.remote.abs.AbsUrls.sanitizeFileNamePart(unit.key)}.part")

        // F1.5/H14 recovery probe: rows lost their flags (the C1 bug) while a
        // file survived, or a flagged row's file vanished while a sibling copy
        // stayed. A ranged probe against the surviving file: a 416 whose total
        // equals its length proves it complete, so the unit is re-linked
        // WITHOUT re-downloading. A 206/200 says the file is partial or the
        // server ignores Range: fall through to a fresh download and leave the
        // file for the F4.6 reconciler.
        if (!part.exists()) {
            val recovery = recoveryCandidate(dir, unit, unit.audioUrl)
            if (recovery != null && probeRecoveryComplete(recovery, unit.audioUrl)) {
                return@withContext bookLock.withLock {
                    // H15: under the book lock the isStopped check is sound -
                    // deleteDownload cancels BEFORE taking the lock, so a
                    // worker that reaches this point after a delete sees the
                    // stop and writes nothing.
                    if (isStopped) return@withLock Result.success()
                    chapterDao.markUnitDownloaded(bookId, source, unitRows.map { it.id }, recovery.absolutePath, System.currentTimeMillis())
                    downloadRepository.enforceCacheLimit(triggerBookId = bookId, triggerSource = BookSource.fromStored(source))
                    chainNext(bookId, source, unit.key, chain, copyAfter)
                }
            }
        }

        val outcome = fetchUnitToFile(part, bookId, source, unit, audioUrl = unit.audioUrl)
        if (outcome.result != FetchResult.DOWNLOADED) {
            return@withContext when (outcome.result) {
                FetchResult.STOPPED -> Result.success()
                FetchResult.RETRY -> retryOrFail(unit.key, chain)
                else -> failure(
                    unit.key, chain,
                    outcome.failureKind?.let { "Litres entitlement: $it" }
                        ?: "deterministic download failure",
                    failureKind = outcome.failureKind,
                )
            }
        }

        // The rotation path may have refreshed the stored URL mid-fetch; the
        // final name follows the CURRENT row URL, and the extension falls back
        // to the response Content-Type when the URL carries none.
        val finalUrl = chapterDao.getChapter(unit.chapters.first().id, bookId, source)?.audioUrl ?: unit.audioUrl
        val final = unitFile(dir, unit.key, finalUrl, outcome.contentType)
        return@withContext bookLock.withLock {
            // The FINALIZE section (H15/M3): isStopped check, rename and the
            // one-transaction row marking happen under the same per-book lock
            // deleteDownload and eviction hold, so a worker can never mark
            // rows back after a delete cleared them. The cancel that precedes
            // the deleter's lock makes isStopped true here.
            if (isStopped) return@withLock Result.success()
            if (final.exists()) final.delete()
            if (!part.renameTo(final)) return@withLock retryOrFail(unit.key, chain)
            reportProgress(1, 1, unit.key)
            chapterDao.markUnitDownloaded(bookId, source, unitRows.map { it.id }, final.absolutePath, System.currentTimeMillis())
            downloadRepository.enforceCacheLimit(triggerBookId = bookId, triggerSource = BookSource.fromStored(source))
            chainNext(bookId, source, unit.key, chain, copyAfter)
        }
    }

    private fun retryOrFail(unitKey: String?, chain: Boolean): Result =
        if (runAttemptCount < MAX_RETRIES) Result.retry() else failure(unitKey, chain, "retries exhausted")

    /** The failure output names the unit AND the chain flag (minor 2): Retry must
     *  re-enqueue a single-chapter failure as single, a book chain as a chain. */
    private fun failure(
        unitKey: String?,
        chain: Boolean,
        message: String,
        failureKind: String? = null,
    ): Result = Result.failure(
        when (unitKey) {
            null -> workDataOf(
                KEY_ERROR to message, KEY_CHAIN to chain,
                *(if (failureKind != null) arrayOf(KEY_FAILURE_KIND to failureKind) else emptyArray()),
            )
            else -> workDataOf(
                KEY_UNIT_KEY to unitKey, KEY_ERROR to message, KEY_CHAIN to chain,
                *(if (failureKind != null) arrayOf(KEY_FAILURE_KIND to failureKind) else emptyArray()),
            )
        },
    )

    /**
     * The unit's surviving file from before the units change: the current-name
     * file or a legacy per-chapter copy under one of the known extensions
     * (the pre-F4 worker wrote `.mp3`; the units worker writes the URL's real
     * extension). Only consulted when no `.part` exists (a `.part` means
     * resume, not recovery).
     */
    private fun recoveryCandidate(dir: File, unit: DownloadUnit, audioUrl: String): File? {
        val candidates = sequence {
            yield(unitFile(dir, unit.key, audioUrl, contentType = null))
            unit.chapters.forEach { chapter ->
                LEGACY_EXTENSIONS.forEach { ext ->
                    yield(File(dir, "${org.readaloud.app.data.remote.abs.AbsUrls.sanitizeFileNamePart(chapter.id)}.$ext"))
                }
            }
        }
        return candidates.firstOrNull { it.exists() && it.length() > 0 }
    }

    /**
     * The F1.5/H14 probe: a ranged GET at the surviving file's length. A 416
     * with a Content-Range total equal to the file length proves the file is
     * complete. Any other answer (206 partial, 200, other codes, IO error)
     * means the file tells us nothing - the caller downloads fresh.
     */
    private suspend fun probeRecoveryComplete(recovery: File, audioUrl: String): Boolean {
        val request = buildRequest(audioUrl, recovery.length())
        val response = try {
            mediaClientFor(source = null, audioUrl = audioUrl).newCall(request).execute()
        } catch (e: IOException) {
            return false
        }
        response.use { resp ->
            if (resp.code != 416) return false
            val total = contentRangeTotal(resp.header("Content-Range"))
            return total != null && total > 0 && recovery.length() == total
        }
    }

    /**
     * Fetches the unit audio into [part], resolving the Range/416/206 cases
     * above. At most one plain re-request after a deleted mismatched file; a
     * second 416 on a plain GET is a broken server and fails deterministically.
     */
    private suspend fun fetchUnitToFile(
        part: File,
        bookId: String,
        source: String,
        unit: DownloadUnit,
        audioUrl: String,
    ): FetchOutcome {
        var url = audioUrl
        // Yandex HLS-master chapters (no offline block, plan R9 addenda):
        // the master-level .m4a is 404 (verified 2026-12-08) - resolve the
        // first variant's representation .m4a (verified 206) before fetching.
        if (source == BookSource.YANDEX_BOOKS.name && url.endsWith(".m3u8")) {
            url = resolveYandexVariantM4a(url) ?: return FetchOutcome(FetchResult.FAIL, null)
        }
        // YouTube (verified live 2026-12-22): googlevideo throttles/drops open-ended
        // plain GETs and `bytes=0-`; download in bounded sequential Range chunks
        // via the chunked transport. It writes the complete file AT `part` and the
        // existing rename-to-.m4a + markUnitDownloaded finalize below runs unchanged.
        if (source == BookSource.YOUTUBE.name) {
            val outcome = youtubeHttpClient.chunkDownloader.downloadToPart(
                linkUrl = url,
                partFile = part,
                isStopped = { isStopped },
                onProgress = { written, total -> reportProgress(written, total, unit.key) },
            )
            return FetchOutcome(
                result = when (outcome.status) {
                    org.readaloud.app.data.remote.youtube.YouTubeChunkedDownloader.Status.COMPLETE ->
                        FetchResult.DOWNLOADED
                    org.readaloud.app.data.remote.youtube.YouTubeChunkedDownloader.Status.STOPPED ->
                        FetchResult.STOPPED
                    org.readaloud.app.data.remote.youtube.YouTubeChunkedDownloader.Status.FAILED ->
                        FetchResult.FAIL
                },
                contentType = if (outcome.status == org.readaloud.app.data.remote.youtube.YouTubeChunkedDownloader.Status.COMPLETE) {
                    "audio/mp4"
                } else {
                    null
                },
            )
        }
        // LITRES (plan LI5.2, design 7): the chapter `audioUrl` is the LINK
        // ENDPOINT - the litres media client resolves it to the signed
        // content URL transparently (the session-id header rides the link
        // fetch; the signed fetch is credential-free).
        val client = mediaClientFor(source = source, audioUrl = url)
        var rangeStart: Long? = if (part.exists()) part.length() else null
        var reRequestedWithoutRange = false
        var rotationRefreshed = false
        var litresFailureKind: String? = null
        while (true) {
            if (isStopped) return FetchOutcome(FetchResult.STOPPED, null)
            val request = buildRequest(url, rangeStart)
            // The catch covers the WHOLE exchange: an IOException while reading
            // the body (mid-download drop) must reach the retry path like a
            // failed execute. The partial file is KEPT, so the next attempt
            // resumes from it with a Range header.
            val response = try {
                client.newCall(request).execute()
            } catch (e: org.readaloud.app.data.remote.youtube.YouTubeStreamUnavailableException) {
                // Link resolution failed (no progressive M4A / bot challenge / refused):
                // deterministic failure, never a blind byte-0 retry loop.
                return FetchOutcome(FetchResult.FAIL, null)
            } catch (e: IOException) {
                return FetchOutcome(FetchResult.RETRY, null)
            }
            var loop = false
            var outcome: FetchOutcome? = null
            try {
                response.use { resp ->
                    val contentType = resp.header("Content-Type")
                    when {
                        resp.code == 206 && (rangeStart ?: 0L) > 0 -> {
                            // An HTML answer to a RESUMED range request is a
                            // captive portal (M1): real 206 bodies are audio.
                            // The check lives here, not before the status
                            // dispatch: servers like nginx and archive.org
                            // also answer 416s and 403/404/410s with HTML
                            // error pages, and treating those as portals
                            // would retry forever and never reach the
                            // rotation refresh.
                            if (contentType?.contains("text/html", ignoreCase = true) == true) {
                                outcome = FetchOutcome(FetchResult.RETRY, null)
                                return@use
                            }
                            val start = contentRangeStart(resp.header("Content-Range"))
                            if (start == rangeStart) {
                                appendWithProgress(part, resp, rangeStart!!, unit.key)
                                outcome = FetchOutcome(FetchResult.DOWNLOADED, contentType)
                            } else {
                                // The server resumed somewhere else: the local
                                // bytes cannot be trusted; restart cleanly.
                                part.delete()
                                rangeStart = null
                                if (reRequestedWithoutRange) {
                                    outcome = FetchOutcome(FetchResult.FAIL, contentType)
                                } else {
                                    reRequestedWithoutRange = true
                                    loop = true
                                }
                            }
                        }
                        resp.code == 200 -> {
                            // The only other answer where HTML means "this is
                            // not the file" (M1): a captive portal page.
                            if (contentType?.contains("text/html", ignoreCase = true) == true) {
                                outcome = FetchOutcome(FetchResult.RETRY, null)
                                return@use
                            }
                            downloadWithProgress(part, resp, unit.key)
                            outcome = FetchOutcome(FetchResult.DOWNLOADED, contentType)
                        }
                        resp.code == 416 -> {
                            // A `Content-Range: bytes * slash total` header names the full size.
                            val total = contentRangeTotal(resp.header("Content-Range"))
                            if (total != null && total > 0 && part.length() == total) {
                                // The .part file is already complete (the H14
                                // recovery path against the resume target).
                                // The extension stays the one chosen when the
                                // download started (the URL's), never the
                                // 416's Content-Type (usually absent or HTML).
                                outcome = FetchOutcome(FetchResult.DOWNLOADED, contentType = null)
                            } else if (!reRequestedWithoutRange) {
                                // Wrong total or no header: start over, plain GET,
                                // inside this same doWork.
                                part.delete()
                                rangeStart = null
                                reRequestedWithoutRange = true
                                loop = true
                            } else {
                                outcome = FetchOutcome(FetchResult.FAIL, contentType = null)
                            }
                        }
                        resp.code in 400..499 -> {
                            // Rotated CDN URL (Knigavuhe provider design 5,
                            // review finding 17): an expired URL answers 403/404
                            // (often with an HTML error page) - refresh the
                            // chapter URLs once and CONTINUE with the fresh URL
                            // in this same run; the .part name follows the unit
                            // key, never the URL, so the resume keeps working.
                            if (source == BookSource.KNIGAVUHE.name && !rotationRefreshed) {
                                rotationRefreshed = true
                                val fresh = refreshAndReadUnitUrl(bookId, source, unit.key)
                                if (fresh != null && fresh != url) {
                                    url = fresh
                                    loop = true
                                }
                            }
                            // Yandex signed URLs rotate per playlist fetch
                            // (investigation 1.3): the same once-per-chain
                            // refresh; the re-fetch re-attaches the session
                            // token (plan Y2.6).
                            else if (source == BookSource.YANDEX_BOOKS.name && !rotationRefreshed) {
                                rotationRefreshed = true
                                val fresh = refreshAndReadUnitUrl(bookId, source, unit.key)
                                if (fresh != null && fresh != url) {
                                    url = fresh
                                    loop = true
                                }
                            }
                            // LITRES (plan LI5.2, design 7): a 401/403 on the
                            // chapter link IS the entitlement boundary - one
                            // entitlement refresh (fresh details re-enter the
                            // entitled tier when the account state changed),
                            // then fail with the kind. Never a retry loop:
                            // the store's own boundary is not transient.
                            else if (source == BookSource.LITRES.name && !rotationRefreshed) {
                                rotationRefreshed = true
                                val freshDetails = catching {
                                    litresBookRepository.getBookDetails(bookId, BookSource.LITRES)
                                }.getOrNull()
                                val entitledNow = freshDetails?.litresEntitled == true
                                if (entitledNow) {
                                    val fresh = freshDetails?.chapters?.firstOrNull {
                                        it.id == unit.key
                                    }?.audioUrl
                                    if (fresh != null) {
                                        url = fresh
                                        loop = true
                                    }
                                } else {
                                    // The kind surfaces AFTER the response body
                                    // closes (the use{} lambda is non-suspend -
                                    // failure() is suspend).
                                    litresFailureKind = when {
                                        freshDetails == null -> null
                                        freshDetails.litresSessionExpired == true -> FAILURE_KIND_SESSION_EXPIRED
                                        else -> FAILURE_KIND_NOT_ENTITLED
                                    }
                                }
                            }
                            if (!loop) {
                                // Client errors will not fix themselves on retry
                                outcome = FetchOutcome(FetchResult.FAIL, contentType = null)
                            }
                        }
                        else -> outcome = FetchOutcome(FetchResult.RETRY, contentType)
                    }
                }
            } catch (e: org.readaloud.app.data.remote.litres.LitresHttpClient.LitresUnauthorizedException) {
                // LI5.2 (design 7): the link fetch answered 401/403 - the
                // entitlement boundary. Not transient: fail with the kind.
                val kind = litresFailureKind ?: FAILURE_KIND_SESSION_EXPIRED
                return FetchOutcome(FetchResult.FAIL, null, failureKind = kind)
            } catch (e: IOException) {
                // `use` already closed the response; the partial file on disk
                // stays for the Range resume on the next attempt.
                return FetchOutcome(FetchResult.RETRY, null)
            }
            if (loop) continue
            outcome?.failureKind?.let { kind ->
                return outcome.copy(failureKind = kind)
            }
            return outcome ?: FetchOutcome(FetchResult.RETRY, null)
        }
    }

    /**
     * One Knigavuhe URL refresh, then the unit's URL as the DB now stores it
     * (null when the refresh failed or the unit vanished from the listing).
     */
    private suspend fun refreshAndReadUnitUrl(bookId: String, source: String, unitKey: String): String? {
        when (source) {
            BookSource.KNIGAVUHE.name -> if (!knigavuheBookRepository.refreshChapterUrls(bookId)) return null
            BookSource.YANDEX_BOOKS.name -> if (!yandexBookRepository.refreshChapterUrls(bookId)) return null
        }
        val rows = chapterDao.getVisibleChapters(bookId, source)
        val unit = downloadUnits(rows.map { it.toDomain() }).firstOrNull { it.key == unitKey }
            ?: return null
        return unit.audioUrl
    }

    /**
     * Resolves the first HLS variant's representation `.m4a` for a Yandex
     * master playlist URL (plan R9 addenda; verified 2026-12-08: the variant
     * path's `play.m4a` serves the full progressive file with Range support;
     * the master-level `.m4a` is 404). One small playlist request per
     * resolved unit.
     */
    private suspend fun resolveYandexVariantM4a(masterUrl: String): String? {
        val master = try {
            okHttpClient.newCall(Request.Builder().url(masterUrl).build()).execute().use { r ->
                if (!r.isSuccessful) return null
                r.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            return null
        }
        val variant = master.lineSequence()
            .filterNot { it.startsWith("#") }
            .firstOrNull { it.isNotBlank() } ?: return null
        val base = masterUrl.substringBeforeLast('/')
        return "$base/$variant".replace(Regex("\\.m3u8(\\?.*)?$"), ".m4a")
    }

    private fun mediaClientFor(source: String?, audioUrl: String): OkHttpClient = when {
        source == BookSource.YOUTUBE.name ||
            audioUrl.toHttpUrlOrNull()?.encodedPath?.startsWith(
                org.readaloud.app.data.remote.youtube.YouTubeLinks.LINK_PATH_PREFIX,
            ) == true -> youtubeHttpClient.mediaClient
        source == BookSource.LITRES.name -> litresHttpClient.mediaClient
        else -> okHttpClient
    }

    private fun buildRequest(audioUrl: String, rangeStart: Long?): Request =
        Request.Builder()
            .url(audioUrl)
            .apply { if (rangeStart != null && rangeStart > 0) header("Range", "bytes=$rangeStart-") }
            .apply {
                // Audiobookshelf chapters need the Bearer header; F3.2 (H9):
                // full base-URL match (scheme, host, port, path prefix), so
                // public sources and neighbour ports never receive the token.
                val audioHttpUrl = audioUrl.toHttpUrlOrNull()
                val token = absTokenHolder.token.value
                if (audioHttpUrl != null && !token.isNullOrBlank() &&
                    absHostHolder.matches(audioHttpUrl)
                ) {
                    header("Authorization", "Bearer $token")
                }
            }
            .build()

    /** The total after the slash of a Content-Range header: both the star-slash
     * form (`bytes *-slash-total`, the 416 answer) and the ranged form
     * (`bytes start-end-slash-total`, a 206). Null when absent/unparseable. */
    private fun contentRangeTotal(header: String?): Long? =
        header?.substringAfterLast('/')?.trim()?.toLongOrNull()

    /** The start offset of a `bytes <start>-<end>/<total>` Content-Range header; null when absent/unparseable. */
    private fun contentRangeStart(header: String?): Long? =
        header?.removePrefix("bytes")?.trim()?.substringBefore('-')?.trim()?.toLongOrNull()

    private suspend fun downloadWithProgress(target: File, response: Response, unitKey: String) {
        val total = response.body?.contentLength() ?: -1L
        response.body!!.byteStream().use { input ->
            target.outputStream().use { output ->
                val buffer = ByteArray(8192)
                var written = 0L
                while (true) {
                    if (isStopped) return
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    written += read
                    reportProgress(written, total, unitKey)
                }
            }
        }
    }

    private suspend fun appendWithProgress(target: File, response: Response, existingSize: Long, unitKey: String) {
        val total = (response.body?.contentLength() ?: -1L) + existingSize
        response.body!!.byteStream().use { input ->
            RandomAccessFile(target, "rw").use { raf ->
                raf.seek(existingSize)
                val buffer = ByteArray(8192)
                var written = existingSize
                while (true) {
                    if (isStopped) return
                    val read = input.read(buffer)
                    if (read == -1) break
                    raf.write(buffer, 0, read)
                    written += read
                    reportProgress(written, total, unitKey)
                }
            }
        }
    }

    /** M23: at most one progress update per second (plus the final 100%). */
    private suspend fun reportProgress(written: Long, total: Long, unitKey: String) {
        if (total <= 0) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastProgressAt < PROGRESS_INTERVAL_MS && written < total) return
        lastProgressAt = now
        setProgress(
            workDataOf(
                KEY_PROGRESS to (written * 100 / total).toInt(),
                KEY_UNIT_KEY to unitKey,
            ),
        )
    }

    /** Legacy per-chapter file extensions the recovery probe recognises. */
    private val LEGACY_EXTENSIONS = listOf("mp3", "m4a", "aac", "ogg", "flac", "wav")

    /**
     * Enqueues the next UNDOWNLOADED unit after the completed one, walking
     * forward past finished units. Only runs when [chain] is true (H13) and
     * the worker was not stopped. Units come from the VISIBLE rows, with
     * stale links re-attached first, like [doWork]. The enqueue is AWAITED:
     * the operation is submitted before the finalize section releases the
     * book lock, so the deleter's second cancel (submitted inside its own
     * lock section) is serialized after it and a chain member cannot escape
     * a delete.
     */
    private suspend fun chainNext(
        bookId: String,
        source: String,
        completedUnitKey: String,
        chain: Boolean,
        copyAfter: Boolean,
    ): Result {
        if (!chain || isStopped) return Result.success()
        chapterDao.reattachStaleDownloadLinks(bookId, source)
        val rows = chapterDao.getVisibleChapters(bookId, source)
        val rowById = rows.associateBy { it.id }
        val units = downloadUnits(rows.map { it.toDomain() })
        var index = units.indexOfFirst { it.key == completedUnitKey }
        while (index != -1 && index < units.lastIndex) {
            index++
            val next = units[index]
            val nextRows = next.chapters.mapNotNull { rowById[it.id] }
            // Entitlement boundary (plan R2): the chain STOPS at the first
            // unit containing locked rows - beyond it is out of the download
            // set even if a later row were somehow unlocked.
            if (nextRows.any { it.locked }) return Result.success()
            if (nextRows.isNotEmpty() && nextRows.all { it.isDownloaded }) continue
            enqueueUnit(
                applicationContext, bookId, source, next.key, chain = true, copyAfter = copyAfter,
                wifiOnly = settingsRepository.settings.first().downloadWifiOnly,
            ).await()
            return Result.success()
        }
        // The chain has no more units: a "Both" download (M22) ends here by
        // enqueueing the copy, which uploads the freshly downloaded files.
        if (copyAfter && !isStopped) {
            enqueueCopyAfterDownload(applicationContext, bookId, source)
        }
        return Result.success()
    }

    /**
     * M22: the "Both" download's copy-after tail. The chain finished, so the
     * freshly downloaded device files exist; the copy uploads them directly
     * (keepLocal). The book row supplies the title/author the copy job names
     * (a missing row is logged and surfaced as a failed copy), the copy's
     * network constraint follows the user's Wi-Fi setting, and a COPYING row
     * is written here so the queue shows the copy from the moment it is
     * requested. The enqueue follows the M2 rule: REPLACE only when the
     * existing copy work is ENQUEUED - a copy already UPLOADING is never
     * cancelled.
     */
    private suspend fun enqueueCopyAfterDownload(context: Context, bookId: String, source: String) {
        val book = bookDao.getById(bookId, source)
        if (book == null) {
            // Log/flag: the copy cannot name itself without the book row.
            android.util.Log.w("ChapterDownloadWorker", "copy-after: book row $source/$bookId missing")
            // The marker-edge-cases round: the FAILED write must never clobber
            // a marker row - an UPLOAD_SENT or FAILED_PENDING_SCAN row keeps
            // its status (a FAILED row would invite a re-upload on Retry).
            val existing = serverCopyRepository.get("$source:$bookId")
            val isMarker = existing?.status == CopyStatus.UPLOAD_SENT ||
                existing?.status == CopyStatus.FAILED_PENDING_SCAN
            if (!isMarker) {
                serverCopyRepository.upsert(
                    ServerCopy("$source:$bookId", status = CopyStatus.FAILED, bookId = bookId, source = source),
                )
            }
            return
        }
        val settings = settingsRepository.settings.first()
        // Blocker 1 (the re-check round): the marker-protecting mark. A row
        // that is UPLOAD_SENT or FAILED_PENDING_SCAN keeps its status - the
        // enqueue below then starts a poll-only attempt (the worker reads
        // the row first), never a fresh upload of a book whose send may be
        // scanning.
        serverCopyRepository.markCopyingUnlessSent(
            ServerCopy("$source:$bookId", status = CopyStatus.COPYING, bookId = bookId, source = source, title = book.title, author = book.author),
        )
        // Blocker 1 (item 9): a REPLACE of an ENQUEUED poll-only work item is
        // harmless now - the replacement reads the protected row and polls.
        AbsCopyWorker.enqueue(
            context = context,
            bookKey = "$source:$bookId",
            bookId = bookId,
            source = source,
            title = book.title,
            author = book.author,
            keepLocal = true,
            wifiOnly = settings.absWifiOnly,
            destination = AbsCopyDestination(
                serverUrl = settings.absUrl,
                libraryId = settings.absLibraryId,
                folderId = settings.absFolderId,
            ),
            replace = AbsCopyWorker.shouldReplace(context, "$source:$bookId"),
        )
    }

    private fun foregroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                applicationContext.getString(R.string.download_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle(applicationContext.getString(R.string.download_notification_title))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        /** LI5.2: the failure kinds (the work-data marker the UI maps:
         *  session-expired offers re-login, not-entitled offers the
         *  buy/trial state; neither is a generic retry). */
        const val KEY_FAILURE_KIND = "litres_failure_kind"
        const val FAILURE_KIND_SESSION_EXPIRED = "litres-session-expired"
        const val FAILURE_KIND_NOT_ENTITLED = "litres-not-entitled"
        const val KEY_BOOK_ID = "book_id"
        const val KEY_SOURCE = "source"
        /** The STABLE unit key (lowest chapter id of the shared-file group). Never the URL. */
        const val KEY_UNIT_KEY = "unit_key"
        /** H13: true only for work enqueued by downloadBook; a single chapter does not chain.
         *  Carried in the failure output too, so Retry re-enqueues with the same shape. */
        const val KEY_CHAIN = "chain"
        /** M22: true when the chain's END must enqueue the "Both" copy. */
        const val KEY_COPY_AFTER = "copy_after"
        const val KEY_PROGRESS = "progress_percent"
        const val KEY_ERROR = "error"
        private const val MAX_RETRIES = 3

        /** M23: about one progress update per second. */
        private const val PROGRESS_INTERVAL_MS = 1_000L

        const val CHANNEL_ID = "downloads"
        const val NOTIFICATION_ID = 4201

        /** Root tag of EVERY download work item: the visible-state query (F4.3) reads it. */
        const val WORK_TAG_ROOT = "download"

        /** Source-scoped per-book tag (Phase 0, report L75): ids are only unique per source. */
        fun bookTag(bookId: String, source: String) = "book:$source:$bookId"

        /**
         * Pre-upgrade tag `"book:<bookId>"` (report L4912): NEVER added to newly
         * enqueued work and NEVER passed to `cancelAllWorkByTag` (it is shared
         * across sources for the same bookId). Used only to LOOK UP legacy
         * in-flight work and filter it by recorded source-scoped `workTag` tag (see
         * `DownloadRepositoryImpl.legacyDownloadWorkInfos`).
         */
        fun legacyBookTag(bookId: String) = "book:$bookId"

        /**
         * Pure filter for a legacy-tagged job's candidate book/source fields:
         * matches THIS source exactly (`inputSource == source`, never guess a
         * missing source — null source returns false) and `inputBookId` either
         * equals [bookId] or is null (the legacy tag already encodes
         * `book:<bookId>`). Pure strings so it is unit-testable on the JVM
         * without constructing `WorkInfo`.
         */
        internal fun isLegacyDownloadForBook(
            inputBookId: String?,
            inputSource: String?,
            bookId: String,
            source: String,
        ): Boolean = (inputBookId == null || inputBookId == bookId) && inputSource == source

        /** Per-book tag that INCLUDES the source (F4.3): ids are only unique per source. */
        fun workTag(bookId: String, source: String) = "download:$source:$bookId"

        /** Unique per unit and per source: the old name ignored the source and collided. */
        fun workName(bookId: String, source: String, unitKey: String) =
            "download:$source:$bookId:$unitKey"

        /**
         * Enqueues one unit download (F4.1). KEEP policy prevents duplicate
         * work - EXCEPT when the only pending work under the unit's unique
         * name is the book's no-op prune request (minor 2, chain-cancel
         * round): a cancel followed by an immediate Download must REPLACE the
         * prune with the download, not KEEP the no-op forever. M19: the
         * CONNECTED constraint keeps downloads off dead networks; nothing
         * here runs without one. Returns the [Operation] so a chain enqueue
         * can be awaited inside the finalize section.
         */
        fun enqueueUnit(
            context: Context,
            bookId: String,
            source: String,
            unitKey: String,
            chain: Boolean,
            copyAfter: Boolean = false,
            replace: Boolean = false,
            wifiOnly: Boolean = false,
        ): androidx.work.Operation {
            // Minor 2: REPLACE when every PENDING work item under the unique
            // name is the prune request; KEEP in every other case (a pending
            // download stays, finished records are irrelevant to KEEP).
            val pending = catching {
                WorkManager.getInstance(context)
                    .getWorkInfosForUniqueWork(workName(bookId, source, unitKey)).get()
                    .filter { !it.state.isFinished }
            }.getOrDefault(emptyList())
            val onlyPrunePending = pending.isNotEmpty() && pending.all { info ->
                info.tags.contains(DownloadRepositoryImpl.PRUNE_TAG)
            }
            val request = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
                .setInputData(
                    workDataOf(
                        KEY_BOOK_ID to bookId,
                        KEY_SOURCE to source,
                        KEY_UNIT_KEY to unitKey,
                        KEY_CHAIN to chain,
                        KEY_COPY_AFTER to copyAfter,
                    )
                )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(WORK_TAG_ROOT)
                .addTag(workTag(bookId, source))
                .addTag(bookTag(bookId, source))
                .build()
            return WorkManager.getInstance(context).enqueueUniqueWork(
                workName(bookId, source, unitKey),
                if (replace || onlyPrunePending) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}
