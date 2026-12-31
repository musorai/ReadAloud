// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readaloud.app.data.remote.abs.AbsClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-book monotonic edit fence shared by local service saves and remote reporters.
 * A sleep/Undo edit is published synchronously before any player callback can save;
 * queued older writes then fail closed instead of overwriting the edited position.
 */
@Singleton
class PlaybackPositionEditFence @Inject constructor() {
    private class BookState {
        val mutex = Mutex()
        @Volatile var latestEditMs = Long.MIN_VALUE
    }

    private val states = ConcurrentHashMap<String, BookState>()

    fun markEdited(bookId: String, positionEditedAtMs: Long) {
        val state = states.computeIfAbsent(bookId) { BookState() }
        synchronized(state) {
            state.latestEditMs = maxOf(state.latestEditMs, positionEditedAtMs)
        }
    }

    suspend fun <T> withWrite(
        bookId: String,
        positionEditedAtMs: Long,
        block: suspend () -> T,
    ): T? {
        val state = states.computeIfAbsent(bookId) { BookState() }
        return state.mutex.withLock {
            if (positionEditedAtMs < state.latestEditMs) return@withLock null
            state.latestEditMs = maxOf(state.latestEditMs, positionEditedAtMs)
            block()
        }
    }
}

/**
 * Progress reporting seam (review remediation plan F2.5, A17): the service
 * pushes the position to the source that tracks server-side progress
 * (Audiobookshelf) through THIS interface, never through the client directly.
 * F3.7 implements the ABS coordinate mapping behind it.
 */
interface ProgressReporter {

    /**
     * Reports the position of [bookId]: [positionMs] is the player's position
     * WITHIN the chapter [chapterId], [durationMs] is the player's duration
     * for that chapter when known (0 when not). The implementation maps to the
     * source's coordinate space (ABS: book-absolute time).
     */
    suspend fun report(
        bookId: String,
        chapterId: String,
        positionMs: Long,
        durationMs: Long,
        positionEditedAtMs: Long = System.currentTimeMillis(),
        timeListenedSeconds: Long? = null,
    )
}

@Singleton
class AbsProgressReporter @Inject constructor(
    private val absClient: AbsClient,
    private val chapterDao: org.readaloud.app.data.local.db.dao.ChapterDao,
    private val editFence: PlaybackPositionEditFence,
) : ProgressReporter {

    /**
     * F3.7 (H6): ABS stores ONE book-absolute time. The player reports the
     * position within the current track, so the reported value is
     * `chapter.startOffsetMs + positionMs`, and the reported duration is the
     * BOOK duration (last offset + duration) — not the track's. An unknown
     * duration anywhere makes the duration null, which the client OMITS from
     * the payload (MINOR-4, never overwrites the server's stored duration),
     * and the push only happens while in the FIRST chapter (review MAJOR-1:
     * later offsets are untrusted) — otherwise nothing is reported and the
     * server position stays "unknown", never finished (M16). Stale
     * downloaded rows are excluded ([ChapterDao.getVisibleChapters], review
     * MINOR-5).
     *
     * `markAsFinishedTimeRemaining` deferral (report L1161): on ABS, a
     * progress PATCH carrying `duration > 0` with less than 10 seconds of
     * `duration - currentTime` remaining (INCLUDING negative remaining, i.e.
     * position past the duration) flips the server's `isFinished = true`.
     * Pushes inside that <10 s window are deferred here in the remote-push
     * policy layer (never in `AbsClient.reportProgress`, which stays a raw
     * transport call) until/instead of marking the book finished prematurely;
     * local `playback_positions` saves in `PlaybackService` are separate and
     * unaffected.
     */
    override suspend fun report(
        bookId: String,
        chapterId: String,
        positionMs: Long,
        durationMs: Long,
        positionEditedAtMs: Long,
        timeListenedSeconds: Long?,
    ) {
        editFence.withWrite(bookId, positionEditedAtMs) {
            val chapters = chapterDao.getVisibleChapters(
                bookId,
                org.readaloud.app.domain.model.BookSource.ABS_SERVER.name,
            )
            val (bookAbsoluteMs, bookDurationMs, inFirstChapter) =
                absReportCoordinates(chapters, chapterId, positionMs)
            if (!inFirstChapter && bookDurationMs == null) return@withWrite // coordinates unknown (M16)
            if (shouldDeferAbsAudioPush(bookAbsoluteMs, bookDurationMs)) return@withWrite
            // Sleep's zero listening delta and edit time are internal ordering context.
            // The verified ABS transport remains flat currentTime/duration only: neither
            // timeListened nor an unverified lastUpdate wire field is invented here.
            absClient.reportProgress(bookId, bookAbsoluteMs, bookDurationMs)
        }
    }
}

/**
 * Pure `markAsFinishedTimeRemaining` guard for ABS audio progress pushes:
 * ABS's `checkForFinished`/`isFinished` side effect fires when `duration > 0`
 * and `duration - currentTime < 10` seconds (strictly less than 10_000 ms,
 * negative remaining included). Unknown or non-positive durations never
 * trigger the window. Pure JVM predicate so the policy is unit-testable
 * without mocking `AbsClient`.
 */
internal fun shouldDeferAbsAudioPush(bookAbsoluteMs: Long, bookDurationMs: Long?): Boolean =
    bookDurationMs != null && bookDurationMs > 0L && (bookDurationMs - bookAbsoluteMs) < 10_000L

/**
 * Pure coordinate half of [AbsProgressReporter.report]: the CACHED chapter
 * rows in [position] order, the playing [chapterId] and the player's
 * [positionMs] WITHIN that chapter come in; the book-absolute time and the
 * book duration (null = unknown, M16) go out.
 *
 * Review MAJOR-1: ONE unknown (null/0) chapter duration makes the BOOK
 * duration unknown — later offsets cannot be trusted past it — and marks the
 * book "coordinates unknown": the reporter then pushes only while playing the
 * FIRST chapter (whose offset is genuinely 0) and skips the push otherwise.
 */
internal fun absReportCoordinates(
    chapters: List<org.readaloud.app.data.local.db.entity.ChapterEntity>,
    chapterId: String,
    positionMs: Long,
): Triple<Long, Long?, Boolean> {
    val ordered = chapters.sortedBy { it.position }
    val durationsKnown = ordered.all { (it.durationMs ?: 0L) > 0 }
    val current = ordered.firstOrNull { it.id == chapterId }
    val bookAbsoluteMs = (current?.startOffsetMs ?: 0L) + positionMs.coerceAtLeast(0)
    val bookDurationMs = if (durationsKnown && ordered.isNotEmpty()) {
        ordered.last().let { it.startOffsetMs + (it.durationMs ?: 0L) }.takeIf { it > 0 }
    } else {
        null
    }
    val inFirstChapter = ordered.firstOrNull()?.id == chapterId
    return Triple(bookAbsoluteMs, bookDurationMs, inFirstChapter)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ProgressReporterModule {

    @Binds
    @Singleton
    abstract fun bindProgressReporter(impl: AbsProgressReporter): ProgressReporter
}
