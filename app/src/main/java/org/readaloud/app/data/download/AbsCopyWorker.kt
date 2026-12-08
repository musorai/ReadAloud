package org.readaloud.app.data.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.remote.abs.AbsClient
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.domain.model.ServerCopy
import org.readaloud.app.domain.repository.ServerCopyRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * Copies one book to the user's Audiobookshelf server (Phase 9 Task 9.5).
 *
 * Stages chapter audio (reusing device downloads when present), uploads the
 * whole book in one multipart request, then records the outcome in
 * `server_copies`. Staging cleanup runs in a NonCancellable finally so a
 * cancelled worker cannot delete files under an in-flight writer.
 *
 * The server has no upload resume, so retries restart from byte 0; the design's
 * 500 "directory already exists" re-lookup keeps that idempotent.
 */
@HiltWorker
class AbsCopyWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val absClient: AbsClient,
    @org.readaloud.app.di.DownloadQualified private val okHttpClient: OkHttpClient,
    private val absSessionBootstrap: org.readaloud.app.data.remote.abs.AbsSessionBootstrap,
    private val chapterDao: org.readaloud.app.data.local.db.dao.ChapterDao,
    private val serverCopyRepository: ServerCopyRepository,
    private val settingsRepository: SettingsRepository,
    private val networkMonitor: NetworkMonitor,
    private val knigavuheBookRepository: org.readaloud.app.data.repository.KnigavuheBookRepository,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val bookKey = inputData.getString(KEY_BOOK_KEY) ?: return Result.failure()
        val bookId = inputData.getString(KEY_BOOK_ID) ?: return Result.failure()
        val source = inputData.getString(KEY_SOURCE) ?: return Result.failure()
        val title = inputData.getString(KEY_TITLE) ?: bookId
        val author = inputData.getString(KEY_AUTHOR) ?: ""
        val keepLocal = inputData.getBoolean(KEY_KEEP_LOCAL, false)

        // F3.1 (H10): restore the stored session in this process before the
        // first ABS request; no-op when the app process already did it.
        absSessionBootstrap.awaitReady()

        serverCopyRepository.upsert(
            ServerCopy(bookKey, status = CopyStatus.COPYING, bookId = bookId, source = source, title = title, author = author),
        )
        postProgressNotification(bookKey, title)

        val settings = settingsRepository.settings.first()
        if (settings.absWifiOnly && !networkMonitor.isOnWifi()) {
            // Gated jobs wait for Wi-Fi; the queue shows "Waiting for Wi-Fi".
            return Result.retry()
        }

        val stagingDir = File(applicationContext.filesDir, "copy-staging/$bookKey")
        return try {
            // Rotated CDN URLs (Knigavuhe provider design 5, review finding
            // 17): a copy may be enqueued long after the page was fetched,
            // so the chapter URLs are refreshed before staging. Failures
            // fall through to the existing policy (a stale fetch fails the
            // copy visibly, never silently).
            if (source == BookSource.KNIGAVUHE.name) {
                org.readaloud.app.util.catching { knigavuheBookRepository.refreshChapterUrls(bookId) }
            }
            val chapters = chapterDao.getChapters(bookId, source)
            if (chapters.isEmpty()) {
                serverCopyRepository.upsert(ServerCopy(bookKey, status = CopyStatus.FAILED, bookId = bookId, source = source, title = title, author = author))
                return Result.failure()
            }

            val files = mutableListOf<Pair<String, File>>()
            for (chapter in chapters) {
                val deviceFile = chapter.localPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0 }
                val staged: File = if (deviceFile != null) {
                    if (keepLocal) {
                        deviceFile
                    } else {
                        stagingDir.mkdirs()
                        val copy = File(stagingDir, "${org.readaloud.app.data.remote.abs.AbsUrls.sanitizeFileNamePart(chapter.id)}.audio")
                        deviceFile.copyTo(copy, overwrite = true)
                        copy
                    }
                } else {
                    stagingDir.mkdirs()
                    val target = File(stagingDir, "${org.readaloud.app.data.remote.abs.AbsUrls.sanitizeFileNamePart(chapter.id)}.audio")
                    if (fetchToFile(chapter.audioUrl, target) == null) {
                        serverCopyRepository.upsert(
                            ServerCopy(bookKey, status = CopyStatus.FAILED, bookId = bookId, source = source, title = title, author = author),
                        )
                        return Result.failure()
                    }
                    target
                }
                files.add(chapterTitle(chapter.title, files.size) to staged)
            }
            if (files.isEmpty()) {
                serverCopyRepository.upsert(ServerCopy(bookKey, status = CopyStatus.FAILED, bookId = bookId, source = source, title = title, author = author))
                return Result.failure()
            }

            val response = absClient.upload(
                title = title,
                author = author,
                libraryId = settings.absLibraryId,
                folderId = settings.absFolderId,
                files = files,
            )
            val resp = response
            val code = resp.code()
            resp.body()?.close()
            run {
                when (code) {
                    200 -> {
                        serverCopyRepository.upsert(
                            ServerCopy(
                                bookKey,
                                status = CopyStatus.COPIED,
                                copiedAt = System.currentTimeMillis(),
                                bookId = bookId,
                                source = source,
                                title = title,
                                author = author,
                            ),
                        )
                        Result.success()
                    }
                    403, 404 -> {
                        serverCopyRepository.upsert(ServerCopy(bookKey, status = CopyStatus.FAILED, bookId = bookId, source = source, title = title, author = author))
                        Result.failure()
                    }
                    500 -> {
                        // Directory exists: treat as already-on-server after a
                        // normalized title+author re-lookup.
                        val matched = org.readaloud.app.util.catching {
                            absClient.items(settings.absLibraryId, 0, 100, "addedAt", true)
                                .results.any { item ->
                                    val meta = item.media?.metadata ?: item.mediaMetadata
                                    val t = meta?.title.orEmpty()
                                    val a = meta?.authorName.orEmpty()
                                    normalize(t) == normalize(title) &&
                                        (author.isBlank() || normalize(a) == normalize(author))
                                }
                        }.getOrDefault(false)
                        serverCopyRepository.upsert(
                            ServerCopy(
                                bookKey,
                                status = if (matched) CopyStatus.COPIED else CopyStatus.FAILED,
                                copiedAt = System.currentTimeMillis(),
                                bookId = bookId,
                                source = source,
                                title = title,
                                author = author,
                            ),
                        )
                        if (matched) Result.success() else Result.failure()
                    }
                    else -> Result.retry()
                }
            }
        } catch (e: IOException) {
            Result.retry()
        } catch (e: Exception) {
            Result.retry()
        } finally {
            // Cleanup outside the cancellable path so a cancelled writer cannot
            // delete files still in flight.
            withContext(NonCancellable) {
                if (isStopped || !keepLocal) {
                    stagingDir.deleteRecursively()
                }
            }
            clearNotification(bookKey)
        }
    }

    private fun postProgressNotification(bookKey: String, title: String) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Server copies", android.app.NotificationManager.IMPORTANCE_LOW),
        )
        val cancel = PendingIntent.getBroadcast(
            applicationContext,
            bookKey.hashCode(),
            AbsCopyCancelReceiver.intent(applicationContext, bookKey),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(applicationContext.getString(org.readaloud.app.R.string.abs_copying))
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .addAction(0, applicationContext.getString(org.readaloud.app.R.string.abs_copy_cancel), cancel)
            .build()
        manager.notify(NOTIFICATION_ID_BASE + bookKey.hashCode(), notification)
    }

    private fun clearNotification(bookKey: String) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        manager.cancel(NOTIFICATION_ID_BASE + bookKey.hashCode())
    }

    private suspend fun fetchToFile(audioUrl: String, target: File): File? {
        val request = Request.Builder().url(audioUrl).build()
        return org.readaloud.app.util.catching {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                target.outputStream().use { out ->
                    response.body!!.byteStream().use { it.copyTo(out) }
                }
                target
            }
        }.getOrNull()
    }

    private fun chapterTitle(title: String, index: Int) = "$title".ifBlank { "chapter-$index" }

    private fun normalize(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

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

        fun workName(bookKey: String) = "abs-copy:$bookKey"

        fun enqueue(
            context: Context,
            bookKey: String,
            bookId: String,
            source: String,
            title: String,
            author: String,
            keepLocal: Boolean,
        ) {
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
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(workName(bookKey), ExistingWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context, bookKey: String) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(bookKey))
        }
    }
}