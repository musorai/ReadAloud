// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.readaloud.app.R
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.remote.abs.AbsSessionBootstrap
import org.readaloud.app.data.remote.abs.AbsTitleAuthorLookup
import org.readaloud.app.data.remote.abs.AbsUrls
import org.readaloud.app.data.remote.abs.AbsChapterUpload
import org.readaloud.app.data.remote.abs.AbsClient
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.domain.model.EntitlementPolicy
import org.readaloud.app.domain.model.ServerCopy
import org.readaloud.app.domain.repository.ServerCopyRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching

/** Retrofit successful and error bodies are independent; close whichever exists. */
internal fun <T> closeCopyResponse(response: retrofit2.Response<T>) {
    (response.body() as? okhttp3.ResponseBody)?.close()
    response.errorBody()?.close()
}

/**
 * Immutable ABS destination snapshot taken at ENQUEUE time (report L76/L83):
 * `(serverUrl, libraryId, folderId)` from the Settings snapshot read by the
 * caller at enqueue. The worker uses ONLY these values (never re-reading
 * `settings.absLibraryId`/`absFolderId` mid-run or on retry) so editing
 * Settings while a copy is queued or retrying cannot move the upload to a
 * different library/folder half-way through.
 */
data class AbsCopyDestination(
    val serverUrl: String,
    val libraryId: String,
    val folderId: String,
)

/**
 * Copies one book to the user's Audiobookshelf server (review remediation
 * plan F4.8, finding H12).
 *
 * THE SAFETY RULE (re-check round on 37ff7b1): the app NEVER uploads unless a
 * SUCCESSFUL lookup said NotFound and no earlier upload of this book may be
 * in flight or pending a scan. ABS 2.38 answers a duplicate upload with 200
 * and APPENDS the files to the existing item (F0.6), and answers ambiguously
 * in several ways (a 500 body, an IOException after the server already read
 * the request), so every ambiguity is handled by the SERVER-COPY ROW's
 * [CopyStatus.UPLOAD_SENT] marker, not by sending again:
 *
 * - per attempt the row's status is read first. UPLOAD_SENT or
 *   FAILED_PENDING_SCAN means an upload of this book was already sent: the
 *   attempt POLLS the title/author lookup for the item id (bounded,
 *   [CopyBackoff]) and never uploads - no attempt and no user Retry can
 *   produce a second upload.
 * - a fresh run performs the MANDATORY pre-upload lookup: Found -> COPIED
 *   with that item's id and NO write to the item (the app did not upload it,
 *   so it never touches its chapters - B2); Inconclusive -> FAILED_INCONCLUSIVE
 *   (refuse to upload); NotFound -> the row is marked UPLOAD_SENT BEFORE the
 *   request is sent, and only then the multipart upload goes out.
 * - an upload answer of 200, 409, 500 or an IOException mid-send is
 *   AMBIGUOUS (the server may have created the item): poll the lookup
 *   (bounded) -> COPIED with the item id, or FAILED_PENDING_SCAN ("on the
 *   server, waiting for its scan") when the scan has not surfaced it yet.
 *   A user Retry of FAILED_PENDING_SCAN turns back into a lookup poll, never
 *   an upload. 400/403/404 are request-level rejections (nothing was
 *   created): the mapped terminal failures. 401 surfaces only after F3.6's
 *   one silent re-login -> FAILED_AUTH.
 * - akniga (D3): the book's ONE audio file uploads once, and the chapter
 *   offsets post to `POST /api/items/{id}/chapters` as `{"chapters":[...]}` -
 *   but ONLY to an item reached through this app's UPLOAD_SENT marker (an
 *   item the app did not upload never gets its chapters overwritten - B2).
 *   The post retries the 500-until-scan with a bounded backoff; when the
 *   bound is exceeded the copy ends COPIED_CHAPTERS_MISSING (the book is on
 *   the server; the marks are missing), never a second upload.
 * - retries are bounded ([MAX_RETRIES]); the mapped terminal failures end
 *   the job. Staging SURVIVES retries (a staged file is reused, the fetch is
 *   not repeated) and is deleted only in a terminal state or an app-requested
 *   cancel; device files upload directly; all blocking IO runs on
 *   Dispatchers.IO; only getVisibleChapters uploads (never stale rows).
 *
 * Long copies hold the `dataSync` foreground ([DownloadForegroundStarter])
 * with the restricted-launch fallback (A11); the ForegroundInfo notification
 * IS the copy notification and its Cancel action is WorkManager's
 * createCancelPendingIntent (M21) - an app-requested cancel deletes the
 * ServerCopy row in the worker's cleanup. The network constraint is
 * UNMETERED when the user gated copies on Wi-Fi, else CONNECTED (M19); the
 * queue's "Waiting for Wi-Fi" derives from the ENQUEUED work state (F4.9).
 */
@HiltWorker
class AbsCopyWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val absClient: AbsClient,
    @org.readaloud.app.di.DownloadQualified private val okHttpClient: OkHttpClient,
    private val absSessionBootstrap: AbsSessionBootstrap,
    private val chapterDao: ChapterDao,
    private val bookDao: BookDao,
    private val serverCopyRepository: ServerCopyRepository,
    private val settingsRepository: SettingsRepository,
    private val foregroundStarter: DownloadForegroundStarter,
    private val backoff: CopyBackoff,
    private val knigavuheBookRepository: org.readaloud.app.data.repository.KnigavuheBookRepository,
    private val libroFmBookRepository: org.readaloud.app.data.repository.LibroFmBookRepository,
    private val libroFmSessionBootstrap: org.readaloud.app.data.remote.librofm.LibroFmSessionBootstrap,
    private val libroFmAuthManager: org.readaloud.app.data.remote.librofm.LibroFmAuthManager,
    private val yandexBookRepository: org.readaloud.app.data.repository.YandexBookRepository,
    private val yandexAuthManager: org.readaloud.app.data.remote.yandex.YandexAuthManager,
    private val litresBookRepository: org.readaloud.app.data.repository.LitresBookRepository,
    private val litresSessionBootstrap: org.readaloud.app.data.remote.litres.LitresSessionBootstrap,
    private val litresAuthManager: org.readaloud.app.data.remote.litres.LitresAuthManager,
    private val litresHttpClient: org.readaloud.app.data.remote.litres.LitresHttpClient,
    private val youtubeHttpClient: org.readaloud.app.data.remote.youtube.YouTubeHttpClient,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val bookKey = inputData.getString(KEY_BOOK_KEY) ?: return@withContext failure(null, CopyStatus.FAILED)
        val bookId = inputData.getString(KEY_BOOK_ID) ?: return@withContext failure(bookKey, CopyStatus.FAILED)
        val source = inputData.getString(KEY_SOURCE) ?: return@withContext failure(bookKey, CopyStatus.FAILED)
        val title = inputData.getString(KEY_TITLE) ?: bookId
        val author = inputData.getString(KEY_AUTHOR) ?: ""
        val keepLocal = inputData.getBoolean(KEY_KEEP_LOCAL, false)
        // Immutable destination snapshot from inputData — read ONCE here and
        // used for lookup, upload and every scan-poll lookup. Never read
        // absLibraryId/absFolderId from settingsRepository in this worker.
        val destLibraryId = inputData.getString(KEY_DEST_LIBRARY_ID).orEmpty()
        val destFolderId = inputData.getString(KEY_DEST_FOLDER_ID).orEmpty()
        val destServerUrl = inputData.getString(KEY_DEST_SERVER_URL).orEmpty()

        // Marker-first for EVERY provider: a previous send only polls, even if
        // its session or opt-in has since expired. Provider failures can never
        // replace this marker with a retryable fresh-upload state.
        val existing = serverCopyRepository.get(bookKey)
        val uploadAlreadySent = EntitlementPolicy.isPollOnly(existing?.status)

        // Layer 4 (LIBROFM provider design 7, plan L3.6 - the L1.5
        // default-deny RELAXED by the owned gate): a background-started
        // process bootstraps the session first (no UI has run), then
        // re-fetches the FRESH entitlement (a copy may be enqueued long
        // before the run) and re-verifies every visible chapter's local
        // file through the playability predicate. Anything short of
        // owned+non-DRM+fully-downloaded fails the copy visibly.
        // LITRES branch (LITRES_PROVIDER_DESIGN 7, plan LI5.4 - the review's
        // findings 9/13): MARKER-FIRST ordering - a row that is UPLOAD_SENT
        // or FAILED_PENDING_SCAN goes poll-only BEFORE any entitlement
        // check (the generic flow's `uploadAlreadySent` handling), so
        // poll-only retries work with an expired session and a Litres auth
        // failure can never overwrite a marker row.
        val isLitres = source == BookSource.LITRES.name
        val isLibroFm = source == BookSource.LIBRO_FM.name
        val isYandex = source == BookSource.YANDEX_BOOKS.name
        val isYoutube = source == BookSource.YOUTUBE.name
        if (isLitres && !uploadAlreadySent) {
            // Non-marker rows pay the bootstrap + fresh-entitlement gate
            // (currently entitled at copy time; DRM never).
            litresSessionBootstrap.awaitReady()
            val signedIn = litresAuthManager.state.value ==
                org.readaloud.app.data.remote.litres.LitresAuthManager.State.SignedIn
            if (!signedIn) {
                return@withContext failure(
                    bookKey, CopyStatus.FAILED, title, author, bookId, source,
                    failureKind = FAILURE_KIND_SESSION_EXPIRED,
                )
            }
            val fresh = catching {
                litresBookRepository.getBookDetails(bookId, BookSource.LITRES)
            }.getOrNull()
            val entitledOk = EntitlementPolicy.copyAllowed(
                details = fresh,
                signedIn = true,
                youtubeCopyEnabled = false,
                libroFmPlayable = { false },
            )
            if (!entitledOk) {
                return@withContext failure(
                    bookKey, CopyStatus.FAILED, title, author, bookId, source,
                    failureKind = FAILURE_KIND_NOT_ENTITLED,
                )
            }
        }
        if (isYandex && !uploadAlreadySent) {
            yandexAuthManager.restore()
            val signedIn = yandexAuthManager.state.value ==
                org.readaloud.app.data.remote.yandex.YandexAuthManager.State.SignedIn
            val fresh = if (signedIn) {
                catching { yandexBookRepository.getBookDetails(bookId, BookSource.YANDEX_BOOKS) }.getOrNull()
            } else {
                null
            }
            if (!EntitlementPolicy.copyAllowed(
                    details = fresh,
                    signedIn = signedIn,
                    youtubeCopyEnabled = false,
                    libroFmPlayable = { false },
                )
            ) {
                return@withContext failure(bookKey, CopyStatus.FAILED, title, author, bookId, source)
            }
        }
        if (isLibroFm && !uploadAlreadySent) {
            libroFmSessionBootstrap.awaitReady()
            val fresh = catching {
                libroFmBookRepository.getBookDetails(bookId, BookSource.LIBRO_FM)
            }.getOrNull()
            val ownedOk = EntitlementPolicy.copyAllowed(
                details = fresh,
                signedIn = libroFmAuthManager.state.value ==
                    org.readaloud.app.data.remote.librofm.LibroFmAuthManager.State.SignedIn,
                youtubeCopyEnabled = false,
                libroFmPlayable = org.readaloud.app.data.remote.librofm.LibroFmPlayback::isPlayable,
            )
            if (!ownedOk) {
                return@withContext failure(bookKey, CopyStatus.FAILED, title, author, bookId, source)
            }
        }

        // YouTube separate opt-in gate (default OFF). Markers skip this gate
        // so changing the setting cannot strand a scan or invite a re-upload.
        if (isYoutube && !uploadAlreadySent && !settingsRepository.settings.first().youtubeCopyToServerEnabled) {
            return@withContext failure(bookKey, CopyStatus.FAILED, title, author, bookId, source)
        }

        // F3.1 (H10): restore the stored session in this process before the
        // first ABS request; no-op when the app process already did it.
        absSessionBootstrap.awaitReady()

        // Destination server consistency guard: AbsClient always talks to the
        // CURRENTLY configured ABS server. If the user connected a different
        // ABS server after enqueue, never look up/upload on that other server
        // for a snapshot naming this copy's original server. Normalized with
        // AbsUrls.normalize so `http://host` and `http://host/` never false-mismatch.
        val snapshotServer = AbsUrls.normalize(destServerUrl)
        val currentServer = absClient.normalize(absClient.configuredUrl())
        if (snapshotServer.isNotBlank() && snapshotServer != currentServer) {
            android.util.Log.w(
                "AbsCopyWorker",
                "ABS server changed since enqueue (snapshot=$snapshotServer, current=$currentServer); " +
                    "refusing copy $bookKey without uploading",
            )
            if (uploadAlreadySent) {
                // Marker-first on server mismatch: a row already UPLOAD_SENT or
                // FAILED_PENDING_SCAN is poll-only and must NOT be rewritten to
                // FAILED (which invited a duplicate upload once the server
                // matched again). Refuse non-retry with ZERO database writes
                // and ZERO ABS network/upload calls; once the configured server
                // matches the snapshot again, a run resumes poll-only.
                return@withContext Result.failure()
            }
            return@withContext failure(bookKey, CopyStatus.FAILED, title, author, bookId, source)
        }

        if (!uploadAlreadySent) {
            serverCopyRepository.upsert(
                ServerCopy(bookKey, status = CopyStatus.COPYING, bookId = bookId, source = source, title = title, author = author),
            )
        }

        // Long copies hold the dataSync foreground (A11) with the
        // restricted-launch fallback; the ForegroundInfo notification IS the
        // copy notification, and its Cancel action is WorkManager's cancel
        // pending intent for THIS work id (M21).
        foregroundStarter.start(this@AbsCopyWorker, foregroundInfo(bookKey, title))

        val stagingDir = verifiedStagingDir(bookKey)
        var terminal = false
        try {
            // Rotated CDN URLs (Knigavuhe provider design 5, review finding
            // 17): a copy may be enqueued long after the page was fetched,
            // so the chapter URLs are refreshed before staging. Failures fall
            // through to the existing policy (a stale fetch fails the copy
            // visibly, never silently).
            if (source == BookSource.KNIGAVUHE.name) {
                catching { knigavuheBookRepository.refreshChapterUrls(bookId) }
            }

            // F4.8: only the VISIBLE listing copies - stale kept rows (the F2
            // re-cache marker) never stage, fetch or upload.
            val chapters = chapterDao.getVisibleChapters(bookId, source)
            val isAkniga = source == BookSource.AKNINGA.name
            // Single-video timestamp chapters share one file -> post offset marks like Akniga.
            // Playlists of distinct videos upload one file per video; ABS tracks each file itself.
            val postChapterMarks = isAkniga ||
                (isYoutube && chapters.map { it.audioUrl }.distinct().size < chapters.size)

            if (uploadAlreadySent) {
                // POLL-ONLY MODE (M1) - BEFORE the visible-chapters check (the
                // marker-edge-cases round): a marker row with no visible
                // chapter rows still polls (writing FAILED here would invite a
                // re-upload on the next Retry); the akniga offsets simply
                // cannot be posted without chapter rows.
                val result = awaitScannedOrPendingScan(
                    bookKey, bookId, title, author, source, postChapterMarks, chapters, destLibraryId,
                )
                // The poll ends in success or a terminal failure only - a
                // reschedule never comes back from it.
                terminal = true
                return@withContext result
            }

            // Non-marker copies may contain only complete, unlocked audio. In
            // particular a capped Yandex preview is not an uploadable book.
            if (chapters.any { !EntitlementPolicy.isDownloadEligible(it.toDomain()) }) {
                terminal = true
                return@withContext failure(bookKey, CopyStatus.FAILED, title, author, bookId, source)
            }
            if (chapters.isEmpty()) {
                terminal = true
                return@withContext failure(bookKey, CopyStatus.FAILED, title, author, bookId, source)
            }

            // The MANDATORY pre-upload lookup. A lookup that THROWS never
            // reaches the upload (B1): retryOrFail, staging kept.
            val lookup = catching {
                absClient.findItemByTitleAuthor(destLibraryId, title, author)
            }
            when (val outcome = lookup.getOrNull()) {
                is AbsTitleAuthorLookup.Found -> {
                    // The book is already on the server - COPIED with that
                    // item's id and NO write to the item (B2): the app did
                    // not upload it, so its chapters are never touched.
                    terminal = true
                    return@withContext success(bookKey, outcome.item.id, title, author, bookId, source)
                }
                AbsTitleAuthorLookup.Inconclusive -> {
                    // The lookup cannot decide (a full search window even
                    // after one wider retry): refuse to upload.
                    terminal = true
                    return@withContext failure(bookKey, CopyStatus.FAILED_INCONCLUSIVE, title, author, bookId, source)
                }
                else -> {
                    if (lookup.isFailure) {
                        // Offline, server down, unparsable answer: the
                        // lookup NEVER decides an upload (B1).
                        return@withContext retryOrFail(bookKey, title, author, bookId, source)
                    }
                    // NotFound: the one upload path.
                }
            }

            // Stage and name the upload files. akniga (D3): the book's ONE
            // audio file uploads ONCE (every chapter shares it); other
            // sources upload ONE file per distinct audio URL (chapters
            // sharing a file never upload it twice). Downloaded chapters
            // upload DIRECTLY from their device files; a non-downloaded
            // chapter is fetched into staging, and a staged file from a
            // PREVIOUS attempt is reused as-is (staging survives retries).
            val files = mutableListOf<Pair<String, File>>()
            val seenUrls = mutableSetOf<String>()
            if (isAkniga) {
                val first = chapters.first()
                val deviceFile = first.localPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0 }
                val file: File
                if (deviceFile != null) {
                    // Device files upload directly (no staging copy).
                    file = deviceFile
                } else {
                    stagingDir.mkdirs()
                    file = File(stagingDir, "${AbsUrls.sanitizeFileNamePart(first.id)}.audio")
                    val stagedAlready = file.exists() && file.length() > 0
                    if (!stagedAlready && fetchToFile(first.audioUrl, file) == null) {
                        val result = retryOrFail(bookKey, title, author, bookId, source)
                        // A cap-out is a terminal state (the staging goes); a
                        // retry keeps the staging for the rescheduled attempt.
                        terminal = runAttemptCount >= MAX_RETRIES
                        return@withContext result
                    }
                }
                files.add(uploadFileName(0, title, first.audioUrl) to file)
            } else {
                chapters.forEachIndexed { index, chapter ->
                    // The dedup identity: audio URL for URL-carrier sources,
                    // the DISTINCT LOCAL FILE for LIBRO_FM (every chapter's
                    // audioUrl is the "" sentinel there - URL dedup would
                    // upload exactly ONE file; plan L3.6/P4).
                    val dedupeKey = if (isLibroFm) {
                        chapter.localPath ?: return@forEachIndexed
                    } else {
                        chapter.audioUrl
                    }
                    if (dedupeKey in seenUrls) {
                        // Chapters sharing one audio URL upload it once.
                        return@forEachIndexed
                    }
                    seenUrls.add(dedupeKey)
                    val deviceFile = chapter.localPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0 }
                    val staged: File
                    if (deviceFile != null) {
                        staged = deviceFile
                    } else {
                        stagingDir.mkdirs()
                        staged = File(stagingDir, "${AbsUrls.sanitizeFileNamePart(chapter.id)}.audio")
                        val stagedAlready = staged.exists() && staged.length() > 0
                        if (!stagedAlready &&
                            (when {
                                isLitres -> fetchToFile(chapter.audioUrl, staged, litresHttpClient.mediaClient)
                                isYoutube -> fetchToFile(chapter.audioUrl, staged, youtubeHttpClient.mediaClient)
                                else -> fetchToFile(chapter.audioUrl, staged)
                            }) == null) {
                            val result = retryOrFail(bookKey, title, author, bookId, source)
                            // A cap-out is a terminal state (the staging goes);
                            // a retry keeps the staging for the rescheduled attempt.
                            terminal = runAttemptCount >= MAX_RETRIES
                            return@withContext result
                        }
                    }
                    val extHint = deviceFile?.extension ?: if (isYoutube) "m4a" else null
                    files.add(uploadFileName(index, chapter.title, chapter.audioUrl, extHint) to staged)
                }
                if (isLibroFm) {
                    // The staged-count assert (plan L3.6/P4): every visible
                    // chapter staged - the localPath dedup must never drop a
                    // local file (rev 1's URL dedup uploaded exactly one).
                    if (files.size != chapters.size) {
                        terminal = true
                        return@withContext failure(bookKey, CopyStatus.FAILED, title, author, bookId, source)
                    }
                }
            }

            // M1 (moved on the re-check round): the row is marked UPLOAD_SENT
            // right before the request is sent - AFTER staging - so a staging
            // fetch failure or a process death during the fetch never leaves
            // a book that was never sent marked as pending on the server.
            // Every ambiguity after this point is handled by the lookup poll
            // and no attempt or user Retry can upload twice.
            serverCopyRepository.upsert(
                ServerCopy(bookKey, status = CopyStatus.UPLOAD_SENT, bookId = bookId, source = source, title = title, author = author),
            )

            // M1: the send. EVERY answer below is handled through the
            // UPLOAD_SENT marker (poll the lookup), never a second upload.
            val response = absClient.upload(
                title = title,
                author = author,
                libraryId = destLibraryId,
                folderId = destFolderId,
                files = files,
            )
            closeCopyResponse(response)
            when (response.code()) {
                200 -> {
                    val result = awaitScannedOrPendingScan(
                        bookKey, bookId, title, author, source, postChapterMarks, chapters, destLibraryId,
                    )
                    // The poll ends in success or a terminal failure only - a
                    // reschedule never comes back from it.
                    terminal = true
                    return@withContext result
                }
                400 -> {
                    // A request-level rejection: nothing was created.
                    terminal = true
                    requestRejected(bookKey, CopyStatus.FAILED, title, author, bookId, source)
                }
                403 -> {
                    terminal = true
                    requestRejected(bookKey, CopyStatus.FAILED_FORBIDDEN, title, author, bookId, source)
                }
                404 -> {
                    terminal = true
                    requestRejected(bookKey, CopyStatus.FAILED_NOT_FOUND, title, author, bookId, source)
                }
                401 -> {
                    // F3.6's withAuthRetry already performed the one silent
                    // re-login; a surfaced 401 is a broken session.
                    terminal = true
                    requestRejected(bookKey, CopyStatus.FAILED_AUTH, title, author, bookId, source)
                }
                else -> {
                    // 409 or any 5xx: AMBIGUOUS - the server may have created
                    // the item even though the answer is an error (M1: the
                    // 2.38 "exists" 500 is not an "exists" verdict).
                    val result = awaitScannedOrPendingScan(
                        bookKey, bookId, title, author, source, postChapterMarks, chapters, destLibraryId,
                    )
                    // The poll ends in success or a terminal failure only - a
                    // reschedule never comes back from it.
                    terminal = true
                    return@withContext result
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IOException) {
            val result = retryOrFail(bookKey, title, author, bookId, source)
            terminal = runAttemptCount >= MAX_RETRIES
            return@withContext result
        } catch (e: Exception) {
            val result = retryOrFail(bookKey, title, author, bookId, source)
            terminal = runAttemptCount >= MAX_RETRIES
            return@withContext result
        } finally {
            // Staging SURVIVES retries (a staged file is reused) and is
            // deleted only in a terminal state or an APP-REQUESTED cancel
            // (M3): a constraint loss, the Android 15 dataSync timeout,
            // preemption or REPLACE all reschedule, so the staging stays for
            // the rescheduled attempt. The row cleanup for an app-requested
            // cancel happens here too (M6).
            withContext(NonCancellable) {
                val appCancelled = stopReasonIsAppCancel()
                if (terminal || appCancelled) {
                    catching { verifiedStagingDir(bookKey).deleteRecursively() }
                }
                if (appCancelled) {
                    // M6 + the re-check round: deleting an UPLOAD_SENT or
                    // FAILED_PENDING_SCAN row invites a duplicate upload while
                    // the first send may still be scanning - a marker row ends
                    // FAILED_PENDING_SCAN (a Retry turns back into a lookup
                    // poll). Only a COPYING row is forgotten.
                    val row = catching { serverCopyRepository.get(bookKey) }.getOrNull()
                    if (row?.status == CopyStatus.UPLOAD_SENT || row?.status == CopyStatus.FAILED_PENDING_SCAN) {
                        catching { serverCopyRepository.upsert(row.copy(status = CopyStatus.FAILED_PENDING_SCAN)) }
                    } else {
                        catching { serverCopyRepository.delete(bookKey) }
                    }
                }
            }
        }
    }

    /**
     * The ambiguous-upload closer (M1): the row is UPLOAD_SENT, so the item
     * may exist pending its scan. Poll the title/author lookup (bounded) -
     * never upload again. Found: COPIED with the item id (akniga posts its
     * D3 offsets first - the item was reached through this app's marker).
     * The bound exceeded: FAILED_PENDING_SCAN, which a user Retry turns back
     * into a lookup poll.
     */
    private suspend fun awaitScannedOrPendingScan(
        bookKey: String,
        bookId: String,
        title: String,
        author: String,
        source: String,
        isAkniga: Boolean,
        chapters: List<org.readaloud.app.data.local.db.entity.ChapterEntity>,
        destLibraryId: String,
    ): Result {
        repeat(backoff.scanAttempts) { attempt ->
            if (isStopped) return pendingScan(bookKey, title, author, bookId, source)
            delay(backoff.scanBaseMs shl attempt)
            val outcome = catching {
                absClient.findItemByTitleAuthor(destLibraryId, title, author)
            }.getOrNull()
            if (outcome is AbsTitleAuthorLookup.Found) {
                val itemId = outcome.item.id
                if (isAkniga && chapters.isNotEmpty()) {
                    val posted = postChaptersWithBackoff(itemId, chapters, bookId)
                    if (!posted) {
                        // D3 fallback: the book IS on the server; the chapter
                        // marks are missing. COPIED-family, never a second
                        // upload.
                        return chaptersMissing(bookKey, itemId, title, author, bookId, source)
                    }
                }
                return success(bookKey, itemId, title, author, bookId, source)
            }
            // NotFound/Inconclusive/failure: the scan has not caught up (or
            // the answer was unparsable); the bounded poll continues.
        }
        return pendingScan(bookKey, title, author, bookId, source)
    }

    /**
     * Posts the akniga chapter offsets (D3) to an item THIS app uploaded.
     * The endpoint answers 500 while the item's media scan is still running
     * and 404 while the item has not surfaced: both retry with a bounded
     * backoff. ANY other code stops the loop (the caller falls back to the
     * chapters-missing state). The LAST chapter's end falls back to the
     * book's duration when the chapter's own is unknown.
     */
    private suspend fun postChaptersWithBackoff(
        itemId: String,
        chapters: List<org.readaloud.app.data.local.db.entity.ChapterEntity>,
        bookId: String,
    ): Boolean {
        val bookDuration = bookDao.getById(bookId, chapters.firstOrNull()?.bookSource ?: "")?.durationMs
        val body = chapters.map { chapter ->
            val startSec = chapter.startOffsetMs / 1000.0
            // The re-check round (minor 5): the LAST chapter's end, when its
            // own duration is unknown, is the BOOK duration - an absolute
            // end, not start + duration (which would run past the file).
            val isLast = chapter.position == chapters.last().position
            val endMs = when {
                chapter.durationMs != null -> chapter.startOffsetMs + chapter.durationMs
                isLast && bookDuration != null -> bookDuration
                else -> chapter.startOffsetMs
            }
            val endSec = endMs / 1000.0
            AbsChapterUpload(
                index = chapter.position - 1,
                start = startSec,
                end = endSec,
                title = chapter.title,
            )
        }
        repeat(backoff.chaptersAttempts) { attempt ->
            if (isStopped) return false
            // The re-check round (minor 7): an IOException from the post is a
            // retryable chapters failure exactly like the 500 - caught and
            // retried inside the bounded loop, ending COPIED_CHAPTERS_MISSING
            // after the bound (never a second upload through the outer catch).
            val response = catching { absClient.postChapters(itemId, body) }.getOrNull()
            response?.let(::closeCopyResponse)
            when {
                response == null -> {
                    // IOException (or another transport failure): retryable.
                }
                response.code() == 200 -> return true
                response.code() == 500 || response.code() == 404 -> Unit
                else -> {
                    // Any other code stops the loop (the D3 fallback applies).
                    return false
                }
            }
            if (attempt < backoff.chaptersAttempts - 1) {
                delay(backoff.chaptersBaseMs shl attempt)
            }
        }
        return false
    }

    /**
     * The re-check round (minor 8): WorkManager 2.12's `getStopReason()` is a
     * plain field read - the `@RequiresApi(31)` on it is lint-only metadata
     * (checked with javap) - and WorkManager itself sets
     * STOP_REASON_CANCELLED_BY_APP, so the field is read on ALL API levels:
     * the app-cancel cleanup must work on API 29-30 too.
     */
    @android.annotation.SuppressLint("NewApi")
    private fun stopReasonIsAppCancel(): Boolean =
        stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP

    /**
     * The upload part name: `NNN - <sanitized title>.<ext>` (F4.8). NNN is the
     * chapter's 1-based position; the title keeps every character except the
     * file-name-hostile ones ([AbsUrls.sanitizeFileNamePart]); the extension
     * comes from the audio URL's path, defaulting to `mp3` (a staged fetch's
     * internal `.audio` suffix and a device file's name never leak into it).
     */
    private fun uploadFileName(
        index: Int,
        title: String,
        audioUrl: String,
        extensionHint: String? = null,
    ): String {
        val number = "%03d".format(java.util.Locale.US, index + 1)
        val safeHint = extensionHint?.lowercase()?.takeIf {
            it.length in 2..4 && it.all(Char::isLetterOrDigit) && it != "part"
        }
        val extension = urlExtension(audioUrl) ?: safeHint ?: "mp3"
        val safeTitle = AbsUrls.sanitizeFileNamePart(title.ifBlank { "chapter-${index + 1}" })
        return "$number - $safeTitle.$extension"
    }

    /**
     * The staging directory for [bookKey]: the raw book key (scraped or
     * server ids) is sanitized to ONE file-name part (M5) and the resulting
     * directory's canonical path is checked to stay under `copy-staging`
     * BEFORE any write or delete - a crafted key can never escape the root.
     */
    private fun verifiedStagingDir(bookKey: String): File {
        val root = File(applicationContext.filesDir, "copy-staging")
        val dir = File(root, AbsUrls.sanitizeFileNamePart(bookKey))
        val rootPath = root.canonicalFile.toPath()
        val dirPath = dir.canonicalFile.toPath()
        if (!dirPath.startsWith(rootPath)) {
            throw IllegalStateException("copy staging escaped its root: $dirPath")
        }
        return dir
    }

    /**
     * Fetches [audioUrl] into [target] through a `.part` file (M4): the
     * response must be successful, non-HTML, and its Content-Length (when
     * present) must match the received bytes; the `.part` is renamed onto the
     * target only then and deleted on any failure, so a truncated file or a
     * captive-portal page is never staged.
     */
    private suspend fun fetchToFile(audioUrl: String, target: File, client: OkHttpClient = okHttpClient): File? =
        catching {
            // YouTube link URLs fetch through bounded-Range chunks (plain open-ended GETs stall on googlevideo).
            if (audioUrl.toHttpUrlOrNull()?.encodedPath?.startsWith(
                    org.readaloud.app.data.remote.youtube.YouTubeLinks.LINK_PATH_PREFIX,
                ) == true
            ) {
                val out = youtubeHttpClient.chunkDownloader.downloadToFinal(
                    linkUrl = audioUrl,
                    targetFile = target,
                    isStopped = { isStopped },
                )
                return@catching if (out.status == org.readaloud.app.data.remote.youtube.YouTubeChunkedDownloader.Status.COMPLETE) {
                    target
                } else {
                    null
                }
            }
            val part = File(target.parentFile, target.name + ".part")
            try {
                client.newCall(Request.Builder().url(audioUrl).build()).execute().use { response ->
                    if (!response.isSuccessful) return null
                    val contentType = response.header("Content-Type")
                    if (contentType?.contains("text/html", ignoreCase = true) == true) {
                        // A captive portal (or error) page is not audio.
                        return null
                    }
                    val expected = response.body?.contentLength() ?: -1L
                    var written = 0L
                    response.body!!.byteStream().use { input ->
                        part.outputStream().use { out ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                out.write(buffer, 0, read)
                                written += read
                            }
                        }
                    }
                    if (expected >= 0 && written != expected) {
                        // Truncated body: the .part is deleted below.
                        return null
                    }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) return null
                    target
                }
            } finally {
                part.delete()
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

    /** D3 fallback: the book is on the server but the akniga marks are missing. */
    private suspend fun chaptersMissing(
        bookKey: String,
        itemId: String,
        title: String = "",
        author: String = "",
        bookId: String = "",
        source: String = "",
    ): Result {
        bookKey.let {
            serverCopyRepository.upsert(
                ServerCopy(
                    it,
                    itemId = itemId,
                    status = CopyStatus.COPIED_CHAPTERS_MISSING,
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

    /** "On the server, waiting for its scan" (M1): retryable, never re-uploads. */
    private suspend fun pendingScan(
        bookKey: String?,
        title: String = "",
        author: String = "",
        bookId: String = "",
        source: String = "",
    ): Result {
        bookKey?.let {
            serverCopyRepository.upsert(
                ServerCopy(
                    it,
                    status = CopyStatus.FAILED_PENDING_SCAN,
                    bookId = bookId,
                    source = source,
                    title = title,
                    author = author,
                ),
            )
        }
        return Result.failure()
    }

    /**
     * Marker-protected terminal non-retry failure (marker-first ordering):
     * writes through [ServerCopyRepository.upsertFailureUnlessMarked] so NO
     * failure routed through here (destination server-mismatch refusal on
     * unmarked rows, entitlement-gate refusals, empty-chapter/staging-count
     * checks and non-marker retry-cap-outs) can overwrite an UPLOAD_SENT or
     * FAILED_PENDING_SCAN marker row or its `itemId`/`copiedAt`. Unmarked rows
     * record [status] while keeping their stored metadata; absent rows are
     * inserted. Ambiguous outcomes never call this for a marker row (they go
     * through `awaitScannedOrPendingScan`/`pendingScan`/`retryOrFail`), and the
     * four definitive request-level HTTP rejections use [requestRejected].
     */
    private suspend fun failure(
        bookKey: String?,
        status: CopyStatus,
        title: String = "",
        author: String = "",
        bookId: String = "",
        source: String = "",
        failureKind: String? = null,
    ): Result {
        bookKey?.let {
            serverCopyRepository.upsertFailureUnlessMarked(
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
        return if (failureKind == null) {
            Result.failure()
        } else {
            // Preserve the provider's session-expired/not-entitled distinction
            // in WorkManager output instead of collapsing both to a generic retry.
            Result.failure(workDataOf(KEY_FAILURE_KIND to failureKind))
        }
    }

    /**
     * Definitive request-level HTTP rejections of THIS run's upload (400, 403,
     * 404, and 401 after the one silent re-login): ABS explicitly refused the
     * request, so NOTHING was created and the send is NOT ambiguous (unlike
     * 409/5xx/IO). Only a non-marker run reaches `upload` (`uploadAlreadySent`
     * rows already returned through poll-only above), and the `UPLOAD_SENT`
     * row present here was written by THIS run moments before this very POST
     * - so recording the specific terminal rejection status over that own
     * pre-send marker (as `statusMaps400ToFailed`, `statusMaps403ToForbidden`,
     * `statusMaps404ToNotFound` and `unauthorizedAfterOneReLoginMapsToAuthFailure`
     * require) never clobbers an earlier in-flight upload marker.
     */
    private suspend fun requestRejected(
        bookKey: String?,
        status: CopyStatus,
        title: String,
        author: String,
        bookId: String,
        source: String,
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

    /** Bounded retries: the WorkManager backoff carries the next attempt. */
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
            // The re-check round: a cap-out must never write FAILED over the
            // UPLOAD_SENT marker - the send may already be on the server
            // pending its scan, and a FAILED row would invite a duplicate
            // upload. A marker row ends FAILED_PENDING_SCAN (a Retry turns
            // back into a lookup poll); only a fresh COPYING row ends FAILED.
            val row = bookKey?.let { key -> catching { serverCopyRepository.get(key) }.getOrNull() }
            if (row?.status == CopyStatus.UPLOAD_SENT || row?.status == CopyStatus.FAILED_PENDING_SCAN) {
                pendingScan(bookKey, title, author, bookId, source)
            } else {
                failure(bookKey, CopyStatus.FAILED, title, author, bookId, source)
            }
        }

    companion object {
        /** LI5.2: the failure kinds (the work-data marker the UI maps). */
        const val FAILURE_KIND_SESSION_EXPIRED = "litres-session-expired"
        const val FAILURE_KIND_NOT_ENTITLED = "litres-not-entitled"
        const val KEY_FAILURE_KIND = ChapterDownloadWorker.KEY_FAILURE_KIND
        const val CHANNEL_ID = "abs_copy"
        const val NOTIFICATION_ID_BASE = 4210

        const val KEY_BOOK_KEY = "book_key"
        const val KEY_BOOK_ID = "book_id"
        const val KEY_SOURCE = "source"
        const val KEY_TITLE = "title"
        const val KEY_AUTHOR = "author"
        const val KEY_KEEP_LOCAL = "keep_local"
        /** Immutable destination snapshot keys (absUrl / absLibraryId / absFolderId at enqueue). */
        const val KEY_DEST_SERVER_URL = "dest_server_url"
        const val KEY_DEST_LIBRARY_ID = "dest_library_id"
        const val KEY_DEST_FOLDER_ID = "dest_folder_id"
        private const val MAX_RETRIES = 3

        /** Root tag of every copy work item: the queue's work-state view (F4.9). */
        const val COPY_TAG_ROOT = "copy"

        /**
         * Per-book tag prefix (`"copy:<bookKey>"`) of every copy work item.
         * Kept on NEW enqueues so book-scoped lookups/cancels find both
         * post-upgrade and pre-upgrade jobs.
         */
        const val COPY_BOOK_TAG_PREFIX = "copy:"

        /** Destination tag prefix (`"copy-dest:<destScope>"`). */
        const val COPY_DEST_TAG_PREFIX = "copy-dest:"

        /** Pre-upgrade unique work name (`"abs-copy:<bookKey>"`) — lookup/cancel of pre-upgrade jobs only. */
        fun legacyWorkName(bookKey: String) = "abs-copy:$bookKey"

        /** Destination-scoped unique work name for new enqueues (`"abs-copy:<destScope>:<bookKey>"`). */
        fun workName(bookKey: String, destScope: String) = "abs-copy:$destScope:$bookKey"

        /**
         * Compact deterministic scope key for an [AbsCopyDestination]: the
         * first 16 hex chars of SHA-256 over `"<normalizedServerUrl>|<libraryId>|<folderId>"`.
         * Pure JVM (`AbsUrls.normalize` + `java.security.MessageDigest`, no
         * Android framework classes) and trailing-slash-insensitive on serverUrl.
         */
        fun destinationScopeKey(destination: AbsCopyDestination): String {
            val material = "${AbsUrls.normalize(destination.serverUrl)}|${destination.libraryId}|${destination.folderId}"
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(material.toByteArray(Charsets.UTF_8))
            val hex = "0123456789abcdef"
            val out = StringBuilder(16)
            for (i in 0 until 8) {
                val v = digest[i].toInt() and 0xFF
                out.append(hex[v ushr 4]).append(hex[v and 0x0F])
            }
            return out.toString()
        }

        /**
         * Finds non-finished copy work for [bookKey] regardless of enqueue era:
         * jobs carrying the stable `COPY_BOOK_TAG_PREFIX + bookKey` tag (both
         * pre- and post-upgrade enqueues carry it) UNION legacy unique-name
         * jobs, distinct by work id. Shared by `shouldReplace`,
         * `CopyWifiSettingWatcher` and tests so a destination-scoped unique
         * name never hides a book's pending work.
         */
        internal fun pendingBookCopyWork(
            workManager: WorkManager,
            bookKey: String,
        ): List<WorkInfo> =
            (workManager.getWorkInfosByTag(COPY_BOOK_TAG_PREFIX + bookKey).get() +
                workManager.getWorkInfosForUniqueWork(legacyWorkName(bookKey)).get())
                .distinctBy { it.id }
                .filter { !it.state.isFinished }

        /** The copy's network constraint: Wi-Fi-only copies wait for UNMETERED (M19). */
        fun requiredNetworkType(wifiOnly: Boolean): NetworkType =
            if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED

        /**
         * Enqueues one copy job with an immutable [destination] snapshot in
         * `inputData`. Unique work name is destination-scoped
         * (`workName(bookKey, destinationScopeKey(destination))`) so two
         * different books (and explicitly separated destination scopes) never
         * share a unique name; tags carry `COPY_TAG_ROOT`,
         * `COPY_BOOK_TAG_PREFIX + bookKey` (kept stable for book-scoped cancel,
         * `shouldReplace`, `CopyWifiSettingWatcher` and queue views) and
         * `COPY_DEST_TAG_PREFIX + destScope`.
         *
         * M19: the constraint is UNMETERED when the user gated copies on Wi-Fi,
         * else CONNECTED. [replace] is for the M8 re-enqueue on a Wi-Fi setting
         * change (only ENQUEUED copies are replaced, never a running upload)
         * and the M22 re-download (the same rule, from the download chain).
         * When [replace] is true, existing pending work of THIS book under the
         * legacy unique name or another destination scope is also cancelled
         * first — `ExistingWorkPolicy.REPLACE` alone only replaces the exact
         * same unique name.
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
            destination: AbsCopyDestination,
            replace: Boolean = false,
        ) {
            val destScope = destinationScopeKey(destination)
            val request = OneTimeWorkRequestBuilder<AbsCopyWorker>()
                .setInputData(
                    workDataOf(
                        KEY_BOOK_KEY to bookKey,
                        KEY_BOOK_ID to bookId,
                        KEY_SOURCE to source,
                        KEY_TITLE to title,
                        KEY_AUTHOR to author,
                        KEY_KEEP_LOCAL to keepLocal,
                        KEY_DEST_SERVER_URL to destination.serverUrl,
                        KEY_DEST_LIBRARY_ID to destination.libraryId,
                        KEY_DEST_FOLDER_ID to destination.folderId,
                    ),
                )
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(requiredNetworkType(wifiOnly)).build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(COPY_TAG_ROOT)
                .addTag(COPY_BOOK_TAG_PREFIX + bookKey)
                .addTag(COPY_DEST_TAG_PREFIX + destScope)
                .build()
            val workManager = WorkManager.getInstance(context)
            if (replace) {
                workManager.cancelAllWorkByTag(COPY_BOOK_TAG_PREFIX + bookKey)
                workManager.cancelUniqueWork(legacyWorkName(bookKey))
            }
            workManager.enqueueUniqueWork(
                workName(bookKey, destScope),
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request,
            )
        }

        /** REPLACE only when the existing copy work is ENQUEUED (M2: never a running upload). */
        fun shouldReplace(context: Context, bookKey: String): Boolean {
            val pending = pendingBookCopyWork(WorkManager.getInstance(context), bookKey)
            return pending.isNotEmpty() && pending.all { it.state == WorkInfo.State.ENQUEUED }
        }

        fun cancel(context: Context, bookKey: String) {
            val workManager = WorkManager.getInstance(context)
            workManager.cancelAllWorkByTag(COPY_BOOK_TAG_PREFIX + bookKey)
            workManager.cancelUniqueWork(legacyWorkName(bookKey))
        }
    }
}
