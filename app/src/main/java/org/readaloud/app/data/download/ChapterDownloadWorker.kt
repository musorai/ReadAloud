package org.readaloud.app.data.download

import android.content.Context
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/**
 * Downloads ONE chapter per work item (Task 4.1).
 *
 * WorkManager caps worker runtime at ~10 minutes, so a per-book worker would be
 * killed for any real audiobook. Instead each chapter is its own work item; on
 * success the worker enqueues the next undownloaded chapter from the DB (chained
 * via unique work names). Files live in app-private storage:
 * filesDir/downloads/{source}/{bookId}/{chapterId}.mp3
 *
 * Resume: if a partial file exists, requests the remainder with a Range header;
 * a 206 response appends, a 200 response restarts the download.
 */
@HiltWorker
class ChapterDownloadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val chapterDao: ChapterDao,
    private val okHttpClient: OkHttpClient,
    private val absTokenHolder: org.readaloud.app.data.remote.abs.AbsTokenHolder,
    private val absHostHolder: org.readaloud.app.data.remote.abs.AbsHostHolder,
    private val knigavuheBookRepository: org.readaloud.app.data.repository.KnigavuheBookRepository,
    private val yandexBookRepository: org.readaloud.app.data.repository.YandexBookRepository,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val bookId = inputData.getString(KEY_BOOK_ID) ?: return@withContext Result.failure()
        val source = inputData.getString(KEY_SOURCE) ?: return@withContext Result.failure()
        val chapterId = inputData.getString(KEY_CHAPTER_ID) ?: return@withContext Result.failure()
        val audioUrl = inputData.getString(KEY_AUDIO_URL) ?: return@withContext Result.failure()

        val dir = File(applicationContext.filesDir, "downloads/$source/$bookId")
        dir.mkdirs()
        // Yandex chapters are AAC (`.m4a`); every other source keeps `.mp3`
        // (plan Y2.6/R6 - the old hardcode fit all previous sources).
        val extension = if (source == BookSource.YANDEX_BOOKS.name) ".m4a" else ".mp3"
        val target = File(dir, "$chapterId$extension")

        // Already downloaded and file intact: just continue the chain
        val existing = chapterDao.getChapter(chapterId)
        if (existing?.isDownloaded == true && target.exists() && target.length() > 0) {
            return@withContext chainNext(bookId, source, chapterId)
        }

        // Entitlement assert (Yandex plan Y2.6/R2, defense in depth): a locked
        // row is never downloadable even if it was enqueued with stale inputs.
        if (existing?.locked == true) return@withContext Result.failure()

        // Yandex HLS-master chapters (no offline block, plan R9 addenda):
        // resolve the first variant's representation `.m4a` - the progressive
        // file the byte-range segments address (verified 2026-12-08).
        var effectiveUrl = audioUrl
        if (source == BookSource.YANDEX_BOOKS.name && audioUrl.endsWith(".m3u8")) {
            effectiveUrl = resolveYandexVariantM4a(audioUrl) ?: return@withContext Result.failure()
        }

        val existingSize = if (target.exists()) target.length() else 0L
        val request = Request.Builder()
            .url(effectiveUrl)
            .apply { if (existingSize > 0) header("Range", "bytes=$existingSize-") }
            .apply {
                // Audiobookshelf chapters need the Bearer header; host-scoped so
                // public sources never receive the token.
                val absHost = absHostHolder.host.value
                val token = absTokenHolder.token.value
                if (absHost != null && !token.isNullOrBlank() &&
                    audioUrl.toHttpUrlOrNull()?.host == absHost
                ) {
                    header("Authorization", "Bearer $token")
                }
            }
            .build()

        val downloaded = try {
            okHttpClient.newCall(request).execute().use { response ->
                when {
                    response.code == 206 && existingSize > 0 -> {
                        appendWithProgress(target, response, existingSize)
                        true
                    }
                    response.code == 200 -> {
                        downloadWithProgress(target, response)
                        true
                    }
                    response.code in 400..499 -> {
                        // Rotated CDN URL (Knigavuhe provider design 5,
                        // review finding 17): refresh the chapter URL once
                        // and re-enqueue with the fresh one. Every other
                        // source keeps the existing policy: client errors
                        // do not fix themselves on retry.
                        if (!inputData.getBoolean(KEY_ROTATION_REFRESHED, false)) {
                            val refreshed: Boolean = when (source) {
                                BookSource.KNIGAVUHE.name ->
                                    knigavuheBookRepository.refreshChapterUrls(bookId)
                                // Yandex signed URLs rotate per playlist fetch
                                // (investigation 1.3); the refresh re-attaches
                                // the session token (plan Y2.6).
                                BookSource.YANDEX_BOOKS.name ->
                                    yandexBookRepository.refreshChapterUrls(bookId)
                                else -> false
                            }
                            val fresh = chapterDao.getChapter(chapterId)
                            if (refreshed && fresh != null && fresh.audioUrl != audioUrl) {
                                enqueueChapter(
                                    bookId, source, chapterId, fresh.audioUrl,
                                    replace = true,
                                    rotationRefreshed = true,
                                )
                            }
                        }
                        // Client errors will not fix themselves on retry
                        return@withContext Result.failure()
                    }
                    else -> {
                        return@withContext retryOrFail()
                    }
                }
            }
        } catch (e: IOException) {
            return@withContext retryOrFail()
        }

        if (!downloaded) return@withContext retryOrFail()

        chapterDao.updateDownloadStatus(
            chapterId = chapterId,
            downloaded = true,
            localPath = target.absolutePath,
            timestamp = System.currentTimeMillis(),
        )
        chainNext(bookId, source, chapterId)
    }

    private fun retryOrFail(): Result =
        if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()

    private suspend fun downloadWithProgress(target: File, response: Response) {
        val total = response.body?.contentLength() ?: -1L
        response.body!!.byteStream().use { input ->
            target.outputStream().use { output ->
                val buffer = ByteArray(8192)
                var written = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    written += read
                    reportProgress(written, total)
                }
            }
        }
    }

    private suspend fun appendWithProgress(target: File, response: Response, existingSize: Long) {
        val total = (response.body?.contentLength() ?: -1L) + existingSize
        response.body!!.byteStream().use { input ->
            RandomAccessFile(target, "rw").use { raf ->
                raf.seek(existingSize)
                val buffer = ByteArray(8192)
                var written = existingSize
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    raf.write(buffer, 0, read)
                    written += read
                    reportProgress(written, total)
                }
            }
        }
    }

    private suspend fun reportProgress(written: Long, total: Long) {
        if (total > 0) {
            setProgress(workDataOf(KEY_PROGRESS to (written * 100 / total).toInt()))
        }
    }

    /**
     * Enqueues the next undownloaded chapter after [completedChapterId], walking
     * forward past any already-downloaded chapters. The chain STOPS at the
     * first locked chapter (Yandex plan R2): everything beyond the entitlement
     * boundary is out of the download set even if a later row were somehow
     * unlocked.
     */
    private suspend fun chainNext(bookId: String, source: String, completedChapterId: String): Result {
        val chapters = chapterDao.getChapters(bookId, source)
        var index = chapters.indexOfFirst { it.id == completedChapterId }
        while (index != -1 && index < chapters.lastIndex) {
            index++
            val next = chapters[index]
            if (next.locked) return Result.success() // entitlement boundary: chain stops
            if (next.isDownloaded) continue
            enqueueChapter(bookId, source, next.id, next.audioUrl)
            return Result.success()
        }
        return Result.success()
    }

    /**
     * Resolves the first HLS variant's representation `.m4a` for a Yandex
     * master playlist URL (plan R9 addenda; verified 2026-12-08: the variant
     * path's `play.m4a` serves the full progressive file with Range support;
     * the master-level `.m4a` is 404). One small playlist request per
     * resolved chapter.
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

    private fun enqueueChapter(
        bookId: String,
        source: String,
        chapterId: String,
        audioUrl: String,
        replace: Boolean = false,
        rotationRefreshed: Boolean = false,
    ) {
        val request = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
            .setInputData(
                workDataOf(
                    KEY_BOOK_ID to bookId,
                    KEY_SOURCE to source,
                    KEY_CHAPTER_ID to chapterId,
                    KEY_AUDIO_URL to audioUrl,
                    KEY_ROTATION_REFRESHED to rotationRefreshed
                )
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(bookTag(bookId))
            .build()
        WorkManager.getInstance(applicationContext)
            .enqueueUniqueWork(
                workName(bookId, chapterId),
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request,
            )
    }

    companion object {
        const val KEY_BOOK_ID = "book_id"
        const val KEY_SOURCE = "source"
        const val KEY_CHAPTER_ID = "chapter_id"
        const val KEY_AUDIO_URL = "audio_url"
        /** One rotation refresh per download chain (bounded, never loops). */
        const val KEY_ROTATION_REFRESHED = "rotation_refreshed"
        const val KEY_PROGRESS = "progress_percent"
        private const val MAX_RETRIES = 3

        fun bookTag(bookId: String) = "book:$bookId"
        fun workName(bookId: String, chapterId: String) = "download:$bookId:$chapterId"

        /** Enqueues a single chapter download; KEEP policy prevents duplicate work. */
        fun enqueue(context: Context, bookId: String, source: BookSource, chapter: Chapter) {
            val request = OneTimeWorkRequestBuilder<ChapterDownloadWorker>()
                .setInputData(
                    workDataOf(
                        KEY_BOOK_ID to bookId,
                        KEY_SOURCE to source.name,
                        KEY_CHAPTER_ID to chapter.id,
                        KEY_AUDIO_URL to chapter.audioUrl,
                    )
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(bookTag(bookId))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(workName(bookId, chapter.id), ExistingWorkPolicy.KEEP, request)
        }
    }
}