package org.readaloud.app.data.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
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
import androidx.work.workDataOf
import android.content.pm.ServiceInfo
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.readaloud.app.R
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.remote.abs.AbsSessionBootstrap
import org.readaloud.app.data.remote.abs.AbsTitleAuthorLookup
import org.readaloud.app.data.remote.abs.AbsUrls
import org.readaloud.app.data.remote.abs.AbsChapterUpload
import org.readaloud.app.data.remote.abs.AbsClient
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.domain.model.ServerCopy
import org.readaloud.app.domain.repository.ServerCopyRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching

/**
 * Copies one book to the user's Audiobookshelf server (review remediation
 * plan F4.8, finding H12).
 *
 * Flow per run (all blocking IO on Dispatchers.IO):
 * - the MANDATORY pre-upload title/author lookup ([AbsClient.findItemByTitleAuthor]):
 *   Found -> COPIED with that item's id and NO upload ("already on your
 *   server"; ABS 2.38 answers a duplicate upload with 200 and APPENDS the
 *   files - F0.6); Inconclusive -> FAILED_INCONCLUSIVE, the copy refuses to
 *   upload instead of risking a duplicate; NotFound -> the upload proceeds.
 * - staging: downloaded chapters upload DIRECTLY from their device files;
 *   only non-downloaded chapters are fetched into `copy-staging/<bookKey>`
 *   (fetch failures retry, keeping the staged files). Staging SURVIVES
 *   retries and is deleted only when the run ends in a terminal state.
 * - one multipart upload; status mapping: 400 -> FAILED, 403 ->
 *   FAILED_FORBIDDEN, 404 -> FAILED_NOT_FOUND, 401 -> FAILED_AUTH (F3.6's
 *   withAuthRetry already performed the one silent re-login; a 401 that
   * still surfaces means the session is broken), 409 or the older 500
 *   "exists" -> a title/author re-lookup, then COPIED with that itemId.
 * - akniga (D3): the book's ONE audio file uploads once, then the chapter
 *   offsets post to `POST /api/items/{id}/chapters` as `{"chapters":[...]}`;
 *   the endpoint answers 500 (and 404) until the server's scan has created
 *   the item and its media, so the post retries with a bounded in-worker
 *   backoff. When the bound is exceeded the run retries (staging kept) and
 *   the next attempt's pre-upload lookup FINDS the uploaded item, whose
 *   chapters are posted then (akniga's offsets are the D3-defined shape of
 *   an akniga server book).
 *
 * Correctness details:
 * - long copies run with a `dataSync` foreground ([DownloadForegroundStarter]);
 *   a restricted background launch falls back to a plain worker (A11). The
 *   ForegroundInfo notification IS the copy notification - no separately
 *   posted one - and its Cancel action uses WorkManager's
 *   createCancelPendingIntent (M21).
 * - Wi-Fi-only copies wait on a `NetworkType.UNMETERED` constraint, others on
 *   `CONNECTED` (M19); the queue's "Waiting for Wi-Fi" comes from
 *   LibraryViewModel's collected settings + network flow (F4.9).
 * - retries are bounded ([MAX_RETRIES]); status-mapped failures are terminal.
 * - M22: a "Both" download chains a copy-after flag through the download
 *   worker, which enqueues THIS copy (keepLocal) once the last unit is done,
 *   so the freshly downloaded files upload.
 */
@HiltWorker
class AbsCopyWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val absClient: AbsClient,
    @org.readaloud.app.di.DownloadQualified private val okHttpClient: OkHttpClient,
    private val absSessionBootstrap: AbsSessionBootstrap,
    private val chapterDao: org.readaloud.app.data.local.db.dao.ChapterDao,
    private val serverCopyRepository: ServerCopyRepository,
    private val settingsRepository: SettingsRepository,
    private val foregroundStarter: DownloadForegroundStarter,
    private val knigavuheBookRepository: org.readaloud.app.data.repository.KnigavuheBookRepository,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val bookKey = inputData.getString(KEY_BOOK_KEY) ?: return@withContext failure(bookKey = null, status = CopyStatus.FAILED)
        val bookId = inputData.getString(KEY_BOOK_ID) ?: return@withContext failure(bookKey, CopyStatus.FAILED)
        val source = inputData.getString(KEY_SOURCE) ?: return@withContext failure(bookKey, CopyStatus.FAILED)
        val title = inputData.getString(KEY_TITLE) ?: bookId
        val author = inputData.getString(KEY_AUTHOR) ?: ""
        val keepLocal = inputData.getBoolean(KEY_KEEP_LOCAL, false)

        // F3.1 (H10): restore the stored session in this process before the
        // first ABS request; no-op when the app process already did it.
        absSessionBootstrap.awaitReady()

        serverCopyRepository.upsert(
            ServerCopy(bookKey, status = CopyStatus.COPYING, bookId = bookId, source = source, title = title, author = author),
        )

        // Long copies hold the dataSync foreground; a restricted background
        // launch falls back to a plain worker (A11). The ForegroundInfo's
        // notification IS the copy notification (M21): WorkManager posts and
        // dismisses it with the worker, and its Cancel action cancels the
        // work through WorkManager's own pending intent.
        foregroundStarter.start(this@AbsCopyWorker, foregroundInfo(bookKey, title))

        val settings = settingsRepository.settings.first()
        // Wi-Fi gating is the work request's constraint (UNMETERED/CONNECTED,
        // M19); the queue's "Waiting for Wi-Fi" is LibraryViewModel's
        // collected settings + network flow (F4.9).

        val stagingDir = File(applicationContext.filesDir, "copy-staging/$bookKey")
        var terminal = false
        try {
            // Rotated CDN URLs (Knigavuhe provider design 5, review finding
            // 17): a copy may be enqueued long after the page was fetched,
            // so the chapter URLs are refreshed before staging. Failures
            // fall through to the existing policy (a stale fetch fails the
            // copy visibly, never silently).
            if (source == BookSource.KNIGAVUHE.name) {
                catching { knigavuheBookRepository.refreshChapterUrls(bookId) }
            }

            // F4.8: only the VISIBLE listing uploads - stale kept rows (the
            // F2 re-cache marker) are never copied.
            val chapters = chapterDao.getVisibleChapters(bookId, source)
            if (chapters.isEmpty()) {
                    terminal = true
                return@withContext failure(bookKey, CopyStatus.FAILED, title = title, author = author, bookId = bookId, source = source)
            }
            val isAkniga = source == BookSource.AKNINGA.name

            // The MANDATORY pre-upload lookup (F0.6: a duplicate upload
            // answers 200 and appends). An akniga book's Found branch also
            // posts the D3 chapter offsets: for akniga the offsets ARE the
            // server book's chapters (D3), and this is what makes a retried
            // run (whose upload already happened) finish the job.
            val lookup = catching { absClient.findItemByTitleAuthor(settings.absLibraryId, title, author) }

            val foundId = when (val outcome = lookup.getOrNull()) {
                is AbsTitleAuthorLookup.Found -> outcome.item.id
                AbsTitleAuthorLookup.Inconclusive -> {
                    terminal = true
                    return@withContext failure(bookKey, CopyStatus.FAILED_INCONCLUSIVE, title = title, author = author, bookId = bookId, source = source)
                }
                else -> {
                    // NotFound proceeds; a lookup failure (offline, server
                    // down) is transient: retry, keeping the staged files.
                    if (lookup.isFailure && runAttemptCount >= MAX_RETRIES) {
                        terminal = true
                        return@withContext failure(bookKey, CopyStatus.FAILED, title = title, author = author, bookId = bookId, source = source)
                    }
                    null
                }
            }
            if (foundId != null) {
                if (isAkniga) {
                    val posted = postChaptersWithBackoff(foundId, chapters)
                    if (!posted) return@withContext retryOrFail(bookKey, title = title, author = author, bookId = bookId, source = source)
                }
                terminal = true
                return@withContext success(bookKey, foundId, title = title, author = author, bookId = bookId, source = source)
            }

            // Stage and name the upload files. akniga (D3): the book's ONE
            // audio file uploads ONCE (every chapter shares it); other
            // sources upload one file per visible chapter. Downloaded
            // chapters upload DIRECTLY from their device files; a
            // non-downloaded chapter is fetched into staging - and a staged
            // file from a PREVIOUS attempt is reused as-is (F4.8: staging
            // survives retries; the fetch failure does not repeat).
            val files = mutableListOf<Pair<String, File>>()
            if (isAkniga) {
                val first = chapters.first()
                val deviceFile = first.localPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0 }
                val file: File
                if (deviceFile != null && keepLocal) {
                    file = deviceFile
                } else {
                    stagingDir.mkdirs()
                    file = File(stagingDir, "${AbsUrls.sanitizeFileNamePart(first.id)}.audio")
                    val stagedAlready = file.exists() && file.length() > 0
                    if (!stagedAlready) {
                        if (deviceFile != null) {
                            deviceFile.copyTo(file, overwrite = true)
                        } else if (fetchToFile(first.audioUrl, file) == null) {
                            // Fetch failures retry; the staged files survive
                            // for the next attempt.
                            return@withContext retryOrFail(bookKey, title = title, author = author, bookId = bookId, source = source)
                        }
                    }
                }
                files.add(uploadFileName(0, title, first.audioUrl) to file)
            } else {
                chapters.forEachIndexed { index, chapter ->
                    val deviceFile = chapter.localPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0 }
                    val staged: File
                    if (deviceFile != null) {
                        // Device files upload DIRECTLY (no staging copy).
                        staged = deviceFile
                    } else {
                        stagingDir.mkdirs()
                        staged = File(stagingDir, "${AbsUrls.sanitizeFileNamePart(chapter.id)}.audio")
                        val stagedAlready = staged.exists() && staged.length() > 0
                        if (!stagedAlready && fetchToFile(chapter.audioUrl, staged) == null) {
                            // Fetch failures retry; the staged files survive
                            // for the next attempt.
                            return@withContext retryOrFail(bookKey, title = title, author = author, bookId = bookId, source = source)
                        }
                    }
                    files.add(uploadFileName(index, chapter.title, chapter.audioUrl) to staged)
                }
            }
            if (files.isEmpty()) {
                terminal = true
                return@withContext failure(bookKey, CopyStatus.FAILED, title = title, author = author, bookId = bookId, source = source)
            }

            val response = absClient.upload(
                title = title,
                author = author,
                libraryId = settings.absLibraryId,
                folderId = settings.absFolderId,
                files = files,
            )
            val itemId: String?
            when (val code = response.code()) {
                200 -> {
                    // A NEW item needs the server's scan before the lookup
                    // sees it (F0.6); akniga must find it for the chapters
                    // post. Poll the lookup with a bounded backoff.
                    itemId = if (isAkniga) awaitScannedItem(settings.absLibraryId, title, author)
                    else null
                    if (isAkniga && itemId == null) {
                        // The scan lagged past the bound: retry (staging
                        // kept); the next attempt's lookup finds the item and
                        // posts the chapters.
                        response.body()?.close()
                        return@withContext retryOrFail(bookKey, title = title, author = author, bookId = bookId, source = source)
                    }
                    if (isAkniga) {
                        val posted = postChaptersWithBackoff(itemId!!, chapters)
                        if (!posted) {
                            response.body()?.close()
                            return@withContext retryOrFail(bookKey, title = title, author = author, bookId = bookId, source = source)
                        }
                    } else {
                        response.body()?.close()
                    }
                    terminal = true
                    return@withContext success(bookKey, itemId, title = title, author = author, bookId = bookId, source = source)
                }
                400 -> {
                    response.body()?.close()
                    terminal = true
                    return@withContext failure(bookKey, CopyStatus.FAILED, title = title, author = author, bookId = bookId, source = source)
                }
                403 -> {
                    response.body()?.close()
                    terminal = true
                    return@withContext failure(bookKey, CopyStatus.FAILED_FORBIDDEN, title = title, author = author, bookId = bookId, source = source)
                }
                404 -> {
                    response.body()?.close()
                    terminal = true
                    return@withContext failure(bookKey, CopyStatus.FAILED_NOT_FOUND, title = title, author = author, bookId = bookId, source = source)
                }
                401 -> {
                    // F3.6's withAuthRetry already performed the one silent
                    // re-login; a surfaced 401 is a broken session.
                    response.body()?.close()
                    terminal = true
                    return@withContext failure(bookKey, CopyStatus.FAILED_AUTH, title = title, author = author, bookId = bookId, source = source)
                }
                // 409 (newer servers) or the older 500 "directory exists":
                // the item is on the server - look it up, then COPIED.
                409, 500 -> {
                    response.body()?.close()
                    val lookedUp = catching {
                        absClient.findItemByTitleAuthor(settings.absLibraryId, title, author)
                    }.getOrNull()
                    itemId = (lookedUp as? AbsTitleAuthorLookup.Found)?.item?.id
                    if (itemId == null && runAttemptCount < MAX_RETRIES) {
                        // The scan has not surfaced the item yet: retry.
                        return@withContext retryOrFail(bookKey, title = title, author = author, bookId = bookId, source = source)
                    }
                    terminal = true
                    return@withContext if (itemId != null) {
                        success(bookKey, itemId, title = title, author = author, bookId = bookId, source = source)
                    } else {
                        failure(bookKey, CopyStatus.FAILED, title = title, author = author, bookId = bookId, source = source)
                    }
                }
                else -> {
                    response.body()?.close()
                    return@withContext retryOrFail(bookKey, title = title, author = author, bookId = bookId, source = source)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IOException) {
            retryOrFail(bookKey, title = title, author = author, bookId = bookId, source = source)
        } catch (e: Exception) {
            retryOrFail(bookKey, title = title, author = author, bookId = bookId, source = source)
        } finally {
            // Staging SURVIVES a retry (the next attempt reuses the staged
            // files) and is deleted only in a terminal state; a stopped
            // worker's staging is garbage and goes too. Cleanup outside the
            // cancellable path so a cancelled worker cannot delete files
            // still in flight.
            withContext(NonCancellable) {
                if (terminal || isStopped) {
                    stagingDir.deleteRecursively()
                }
            }
        }
    }

    /**
     * Polls the title/author lookup until the server's scan surfaces the
     * freshly uploaded item, with a bounded backoff. Null when the bound is
     * exceeded (the caller retries - staging survives).
     */
    private suspend fun awaitScannedItem(libraryId: String, title: String, author: String): String? {
        repeat(SCAN_POLL_ATTEMPTS) { attempt ->
            if (isStopped) return null
            delay(SCAN_POLL_BASE_MS shl attempt)
            val outcome = catching { absClient.findItemByTitleAuthor(libraryId, title, author) }
                .getOrNull()
            if (outcome is AbsTitleAuthorLookup.Found) return outcome.item.id
            // Inconclusive/NotFound: the scan has not caught up; try again.
        }
        return null
    }

    /**
     * Posts the akniga chapter offsets (D3). The endpoint answers 500 while
     * the item's media scan is still running and 404 while the item itself
     * has not surfaced, so both retry with a bounded backoff; a definitive
     * answer (200 or any other code) ends the loop.
     */
    private suspend fun postChaptersWithBackoff(itemId: String, chapters: List<org.readaloud.app.data.local.db.entity.ChapterEntity>): Boolean {
        val body = chapters.map { chapter ->
            AbsChapterUpload(
                index = chapter.position - 1,
                start = chapter.startOffsetMs / 1000.0,
                end = (chapter.startOffsetMs + (chapter.durationMs ?: 0L)) / 1000.0,
                title = chapter.title,
            )
        }
        repeat(CHAPTERS_POST_ATTEMPTS) { attempt ->
            if (isStopped) return false
            val response = absClient.postChapters(itemId, body)
            when (response.code()) {
                200 -> {
                    response.body()?.close()
                    return true
                }
                500, 404 -> response.body()?.close()
                else -> response.body()?.close()
            }
            if (attempt < CHAPTERS_POST_ATTEMPTS - 1) {
                delay(CHAPTERS_POST_BASE_MS shl attempt)
            }
        }
        return false
    }

    /**
     * The upload part name: `NNN - <sanitized title>.<ext>` (F4.8). NNN is
     * the chapter's 1-based position; the title keeps every character except
     * the file-name-hostile ones ([AbsUrls.sanitizeFileNamePart]); the
     * extension comes from the file's own name, defaulting to `mp3`.
     */
    /**
     * The upload part name: `NNN - <sanitized title>.<ext>` (F4.8). NNN is the
     * chapter's 1-based position; the title keeps every character except the
     * file-name-hostile ones ([AbsUrls.sanitizeFileNamePart]); the extension
     * comes from the audio URL's path, defaulting to `mp3` (a staged fetch's
     * internal `.audio` suffix and a device file's name never leak into it).
     */
    private fun uploadFileName(index: Int, title: String, audioUrl: String): String {
        val number = "%03d".format(java.util.Locale.US, index + 1)
        val extension = urlExtension(audioUrl) ?: "mp3"
        val safeTitle = AbsUrls.sanitizeFileNamePart(title.ifBlank { "chapter-${index + 1}" })
        return "$number - $safeTitle.$extension"
    }

    private suspend fun fetchToFile(audioUrl: String, target: File): File? =
        catching {
            okHttpClient.newCall(Request.Builder().url(audioUrl).build()).execute().use { response ->
                if (!response.isSuccessful) return null
                target.outputStream().use { out ->
                    response.body!!.byteStream().use { it.copyTo(out) }
                }
                target
            }
        }.getOrNull()

    private fun foregroundInfo(bookKey: String, title: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                applicationContext.getString(R.string.abs_copy_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle(title.ifBlank { applicationContext.getString(R.string.abs_copying) })
            .setContentText(applicationContext.getString(R.string.abs_copying))
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            // M21: WorkManager's own cancel pending intent for THIS work id.
            .addAction(
                0,
                applicationContext.getString(R.string.abs_copy_cancel),
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id),
            )
            .build()
        return ForegroundInfo(
            NOTIFICATION_ID_BASE + bookKey.hashCode(),
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private suspend fun success(
        bookKey: String?,
        itemId: String?,
        title: String = "",
        author: String = "",
        bookId: String = "",
        source: String = "",
    ): Result {
        bookKey?.let {
            serverCopyRepository.upsert(
                ServerCopy(
                    it,
                    itemId = itemId,
                    status = CopyStatus.COPIED,
                    copiedAt = System.currentTimeMillis(),
                    bookId = bookId,
                    source = source,
                    title = title,
                    author = author,
                ),
            )
        }
        return Result.success()
    }

    private suspend fun failure(
        bookKey: String?,
        status: CopyStatus,
        title: String = "",
        author: String = "",
        bookId: String = "",
        source: String = "",
    ): Result {
        bookKey?.let {
            serverCopyRepository.upsert(
                ServerCopy(
                    it,
                    status = status,
                    bookId = bookId,
                    source = source,
                    title = title,
                    author = author,
                ),
            )
        }
        return Result.failure()
    }

    private suspend fun retryOrFail(
        bookKey: String?,
        title: String = "",
        author: String = "",
        bookId: String = "",
        source: String = "",
    ): Result =
        if (runAttemptCount < MAX_RETRIES) {
            Result.retry()
        } else {
            failure(bookKey, CopyStatus.FAILED, title = title, author = author, bookId = bookId, source = source)
        }
    companion object {
        const val CHANNEL_ID = "abs_copy"
        const val NOTIFICATION_ID_BASE = 4210

        const val KEY_BOOK_KEY = "book_key"
        const val KEY_BOOK_ID = "book_id"
        const val KEY_SOURCE = "source"
        const val KEY_TITLE = "title"
        const val KEY_AUTHOR = "author"
        const val KEY_KEEP_LOCAL = "keep_local"
        private const val MAX_RETRIES = 3

        /** The bounded backoff for the D3 chapters post (500 until the scan). */
        private const val CHAPTERS_POST_ATTEMPTS = 5
        private const val CHAPTERS_POST_BASE_MS = 2_000L

        /** The bounded backoff for the post-upload scan poll. */
        private const val SCAN_POLL_ATTEMPTS = 5
        private const val SCAN_POLL_BASE_MS = 1_000L

        fun workName(bookKey: String) = "abs-copy:$bookKey"

        /**
         * Enqueues one copy job. M19: the constraint is UNMETERED when the
         * user gated copies on Wi-Fi, else CONNECTED - WorkManager waits for
         * the network, and the queue's "Waiting for Wi-Fi" (F4.9) reflects
         * the unmet constraint.
         */
        fun enqueue(
            context: Context,
            bookKey: String,
            bookId: String,
            source: String,
            title: String,
            author: String,
            keepLocal: Boolean,
            wifiOnly: Boolean,
            replace: Boolean = false,
        ) {
            val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val request = OneTimeWorkRequestBuilder<AbsCopyWorker>()
                .setInputData(
                    workDataOf(
                        KEY_BOOK_KEY to bookKey,
                        KEY_BOOK_ID to bookId,
                        KEY_SOURCE to source,
                        KEY_TITLE to title,
                        KEY_AUTHOR to author,
                        KEY_KEEP_LOCAL to keepLocal,
                    ),
                )
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(networkType).build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(
                    workName(bookKey),
                    if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                    request,
                )
        }

        fun cancel(context: Context, bookKey: String) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(bookKey))
        }
    }
}
