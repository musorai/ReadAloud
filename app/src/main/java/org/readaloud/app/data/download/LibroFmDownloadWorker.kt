// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecretRead
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.remote.librofm.LibroFmApi
import org.readaloud.app.data.remote.librofm.LibroFmAuthManager
import org.readaloud.app.data.remote.librofm.LibroFmHttpClient
import org.readaloud.app.data.remote.librofm.LibroFmSessionBootstrap
import org.readaloud.app.data.remote.librofm.dto.LibroFmManifestResponse
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.util.catching

/**
 * The libro.fm whole-book download worker (LIBROFM provider design 7,
 * plan L3.2). THE row-existence invariant (design 6): chapter rows are
 * written ONLY here, after their local audio exists - no other code path
 * persists LIBRO_FM chapters.
 *
 * Pipeline (design 7):
 * 1. session bootstrap -> manifest (API 401 = session-expired failure, the
 *    ladder; never a retry loop);
 * 2. each `parts[].url` downloads as `<name>.zip.part` with Range resume and
 *    the refresh-identity rule (Content-Range total mismatch -> restart -
 *    bytes from different manifest generations are never spliced); a CDN
 *    that ignores Range gets a single no-resume download (bounded by the
 *    free-space pre-check);
 * 3. the free-space pre-check (design 7 step 3): the extraction estimate +
 *    reserve must fit before extraction;
 * 4. extraction through [LibroFmZip] (guards: entry cap, expansion cap,
 *    corrupt-zip book failure) into suffix-final `.part` staging files the
 *    reconciler preserves unmodified;
 * 5. the completeness gate: extracted count == manifest track count;
 * 6. atomic commit: chapter rows (`audioUrl=""` sentinel + localPath +
 *    manifest titles/durations) + downloaded flags, under the per-book lock;
 *    the ZIP parts are deleted only after the commit; a crash before the
 *    commit is recovered by the next run (re-extract from the surviving
 *    `.zip.part` files, no re-download);
 * 7. `enforceCacheLimit` runs with real per-file sizes (the shared
 *    lifecycle, plan L3.1).
 *
 * The work uses the SAME root-tag convention as `ChapterDownloadWorker`
 * (`download:<source>:<bookId>`), so the shared observation/cancel/delete
 * surfaces drive it unchanged (plan L3.1).
 */
@HiltWorker
class LibroFmDownloadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val chapterDao: ChapterDao,
    private val secretStore: SecureSecretStore,
    private val authManager: LibroFmAuthManager,
    private val bootstrap: LibroFmSessionBootstrap,
    private val api: LibroFmApi,
    private val json: Json,
    @org.readaloud.app.di.DownloadQualified private val okHttpClient: OkHttpClient,
    private val downloadRepository: DownloadRepository,
    private val downloadLocks: DownloadLocks,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val bookId = inputData.getString(KEY_BOOK_ID) ?: return@withContext Result.failure()
        val source = BookSource.LIBRO_FM
        bootstrap.awaitReady()
        val bearer = bearerToken()
        if (bearer == null) {
            return@withContext expiredFailure(bookId)
        }
        val manifest = try {
            json.decodeFromString(LibroFmManifestResponse.serializer(), api.downloadManifest(bookId, bearer))
        } catch (e: LibroFmHttpClient.LibroFmUnauthorizedException) {
            authManager.markExpired()
            return@withContext expiredFailure(bookId)
        } catch (e: Exception) {
            return@withContext failed(bookId, e.message)
        }
        val tracks = manifest.tracks.sortedBy { it.number }
        val numbers = tracks.map { it.number }
        if (numbers.size != numbers.distinct().size || numbers.any { it <= 0 }) {
            return@withContext failed(bookId, "invalid manifest (track numbers)")
        }
        val compressedTotal = manifest.parts.sumOf { it.sizeBytes ?: 0L }
        val dir = File(File(applicationContext.filesDir, "downloads"), "${source.name}/$bookId")

        // 3. The free-space pre-check BEFORE extraction (design 7 step 3).
        // The book directory is created first: usableSpace on a
        // not-yet-existing File is 0, which would trip the check always.
        dir.mkdirs()
        val estimate = compressedTotal * LibroFmZip.MAX_EXPANSION_RATIO +
            LibroFmZip.MAX_EXPANSION_SLACK_BYTES + RESERVE_BYTES
        if (dir.usableSpace < estimate) {
            return@withContext failed(bookId, "insufficient space")
        }
        // 2. Download + extract part by part (extraction runs as soon as a
        //    part completes; staging keeps the suffix-final `.part` naming).
        val extracted = mutableListOf<File>()
        var partsDone = 0
        for ((index, part) in manifest.parts.withIndex()) {
            val zipPart = File(dir, "part-%03d.zip.part".format(index + 1))
            val ok = downloadPartWithResume(part.url, zipPart, part.sizeBytes) { downloaded, total ->
                val perPart = downloaded.toDouble() / total.coerceAtLeast(1)
                val percent = ((index + perPart) / manifest.parts.size * 100).toInt()
                setProgress(workDataOf(ChapterDownloadWorker.KEY_PROGRESS to percent.coerceIn(0, 100)))
            }
            if (!ok) {
                return@withContext failed(bookId, "part ${index + 1} download failed")
            }
            extracted += try {
                LibroFmZip.extract(zipPart, dir, part.sizeBytes ?: zipPart.length())
            } catch (e: Exception) {
                // Corrupt zip / guard violation: a book-level failure with
                // staging cleanup (design 7 step 4) - never a crash.
                cleanupStaging(dir)
                return@withContext failed(bookId, e.message)
            }
            partsDone++
            setProgress(workDataOf(ChapterDownloadWorker.KEY_PROGRESS to (partsDone * 100 / manifest.parts.size)))
        }

        // 5. The completeness gate (design 7 step 4): extracted count == the
        //    manifest's track count - missing/extra tracks fail the book.
        if (!LibroFmZip.validateCompleteness(extracted, tracks.size)) {
            cleanupStaging(dir)
            return@withContext failed(
                bookId,
                "track count ${extracted.size} != ${tracks.size}",
            )
        }

        // 6. Finalise (rename to the chapter-id stems; the reconciler matches
        //    rows by stem) then commit atomically under the book lock.
        val now = System.currentTimeMillis()
        val chapters = tracks.mapIndexed { i, track ->
            val final = File(dir, chapterId(bookId, track.number) + ".mp3")
            check(extracted[i].renameTo(final)) { "rename failed: ${extracted[i].name}" }
            Chapter(
                id = chapterId(bookId, track.number),
                bookId = bookId,
                bookSource = source,
                position = track.number,
                title = track.chapterTitle?.takeIf { it.isNotBlank() } ?: "Chapter ${track.number}",
                audioUrl = "", // local-only sentinel (design 6): no remote URL exists
                durationMs = track.lengthMsec ?: track.lengthSec?.times(1000),
                localPath = final.absolutePath,
            )
        }
        downloadLocks.forBook(bookId, source.name).withLock {
            chapters.forEach { chapter ->
                chapterDao.insertOrIgnore(chapter.toEntity().copy(isDownloaded = true, localPath = chapter.localPath))
                chapterDao.updateDownloadStatus(
                    chapterId = chapter.id,
                    bookId = chapter.bookId,
                    source = chapter.bookSource.name,
                    downloaded = true,
                    localPath = chapter.localPath,
                    timestamp = now,
                )
            }
        }
        // The ZIP parts go only AFTER the commit (the crash-recovery source).
        manifest.parts.indices.forEach { i ->
            catching { File(dir, "part-%03d.zip.part".format(i + 1)).delete() }
        }
        downloadRepository.enforceCacheLimit(triggerBookId = bookId, triggerSource = source)
        Result.success()
    }

    /** A book directory holding only staging (no committed rows) is cleaned. */
    private fun cleanupStaging(dir: File) {
        dir.listFiles().orEmpty()
            .filter { it.name.endsWith(".part") }
            .forEach { it.delete() }
    }

    /**
     * Range-resume download with the refresh-identity rule (design 7 step 2):
     * a resume requires the served total to match the recorded expectation,
     * else the part restarts from zero - bytes from different manifest
     * generations are never spliced. A CDN that ignores Range (plain 200 on
     * a ranged request) gets a single bounded no-resume download. No
     * lambda-wrapped response handling: the restart path `continue`s the
     * attempt loop (the L1.6 lesson at a second scale - returning from a
     * lambda here looped the SAME request forever).
     */
    private suspend fun downloadPartWithResume(
        url: String,
        target: File,
        expectedSize: Long?,
        onProgress: suspend (downloaded: Long, total: Long) -> Unit,
    ): Boolean = catching {
        var offset = if (target.exists()) target.length() else 0L
        var restarted = false
        for (hop in 0..1) {
            val request = Request.Builder()
                .url(url)
                .header("Range", "bytes=$offset-")
                .build()
            val response = okHttpClient.newCall(request).execute()
            val code = response.code
            val contentRange = response.header("Content-Range")
            if (code in 300..399) {
                // Signed CDN URLs do not redirect; treat as a failure.
                response.close()
                return false
            }
            when {
                code == 206 -> {
                    val total = contentRangeTotal(contentRange) ?: expectedSize ?: -1L
                    if (expectedSize != null && total > 0 && total != expectedSize && !restarted) {
                        // A different manifest generation: restart cleanly.
                        restarted = true
                        offset = 0L
                        target.writeBytes(ByteArray(0))
                        response.close()
                        continue
                    }
                    val body = response.body
                    if (body == null) {
                        response.close()
                        return false
                    }
                    java.io.FileOutputStream(target, true).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var written = offset
                        body.byteStream().use { input ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                out.write(buffer, 0, read)
                                written += read
                                onProgress(written, total.coerceAtLeast(written))
                            }
                        }
                    }
                    response.close()
                    return true
                }
                code == 200 -> {
                    // The CDN ignored Range: one bounded no-resume download
                    // (bounded by the free-space pre-check, design 7).
                    val body = response.body
                    if (body == null) {
                        response.close()
                        return false
                    }
                    java.io.FileOutputStream(target, false).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        body.byteStream().use { input ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                out.write(buffer, 0, read)
                                written += read
                                onProgress(written, expectedSize ?: written)
                            }
                        }
                    }
                    response.close()
                    return true
                }
                code == 416 -> {
                    // Range past the end: the part is already complete.
                    response.close()
                    return expectedSize == null || target.length() == expectedSize
                }
                else -> {
                    // 403/404 on the signed URL: the refresh is the CALLER's
                    // decision (the failure matrix, design 5) - this worker
                    // fails the book instead of refreshing mid-stream.
                    response.close()
                    return false
                }
            }
        }
        false
    }.getOrDefault(false)

    private fun contentRangeTotal(header: String?): Long? =
        header?.substringAfterLast("/")?.toLongOrNull()

    private suspend fun bearerToken(): String? =
        when (val read = secretStore.read(SecretKey.LIBRO_FM_TOKEN)) {
            is SecretRead.Value -> read.text.takeIf { it.isNotBlank() }
            is SecretRead.Corrupt -> {
                secretStore.delete(SecretKey.LIBRO_FM_TOKEN)
                null
            }
            SecretRead.Absent -> null
        }

    private fun chapterId(bookId: String, number: Int): String = "librofm-$bookId-t$number"

    private fun expiredFailure(bookId: String): Result =
        Result.failure(
            workDataOf(
                ChapterDownloadWorker.KEY_UNIT_KEY to bookId,
                ChapterDownloadWorker.KEY_CHAIN to false,
                ChapterDownloadWorker.KEY_FAILURE_KIND to FAILURE_KIND_SESSION_EXPIRED,
                KEY_SESSION_EXPIRED to true,
            ),
        )

    private fun failed(bookId: String, message: String?): Result =
        Result.failure(
            workDataOf(
                ChapterDownloadWorker.KEY_UNIT_KEY to bookId,
                ChapterDownloadWorker.KEY_CHAIN to false,
                ChapterDownloadWorker.KEY_FAILURE_KIND to FAILURE_KIND_DOWNLOAD_FAILED,
                KEY_FAILED to message,
            ),
        )

    companion object {
        const val KEY_BOOK_ID = "librofm_book_id"
        const val KEY_FAILED = "librofm_failed"
        const val KEY_SESSION_EXPIRED = "librofm_session_expired"
        const val FAILURE_KIND_SESSION_EXPIRED = "librofm-session-expired"
        const val FAILURE_KIND_DOWNLOAD_FAILED = "librofm-download-failed"
        private const val WORK_NAME_PREFIX = "librofm-download:"
        private const val RESERVE_BYTES = 64L * 1024L * 1024L

        /**
         * The per-book tag convention matches `ChapterDownloadWorker`'s
         * (`download:<source>:<bookId>`), so the shared observation/cancel/
         * delete surfaces drive this worker unchanged (plan L3.1).
         */
        fun enqueue(
            context: Context,
            bookId: String,
            replaced: Boolean = false,
            wifiOnly: Boolean = false,
        ) {
            val policy = if (replaced) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            androidx.work.WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME_PREFIX + bookId,
                policy,
                androidx.work.OneTimeWorkRequestBuilder<LibroFmDownloadWorker>()
                    .setInputData(workDataOf(KEY_BOOK_ID to bookId))
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                            .build(),
                    )
                    .addTag(ChapterDownloadWorker.WORK_TAG_ROOT)
                    .addTag("${ChapterDownloadWorker.WORK_TAG_ROOT}:${BookSource.LIBRO_FM.name}:$bookId")
                    .addTag(ChapterDownloadWorker.bookTag(bookId, BookSource.LIBRO_FM.name))
                    .build(),
            )
        }
    }
}
