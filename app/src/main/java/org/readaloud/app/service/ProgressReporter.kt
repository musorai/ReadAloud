package org.readaloud.app.service

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import org.readaloud.app.data.remote.abs.AbsClient
import javax.inject.Inject
import javax.inject.Singleton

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
    suspend fun report(bookId: String, chapterId: String, positionMs: Long, durationMs: Long)
}

@Singleton
class AbsProgressReporter @Inject constructor(
    private val absClient: AbsClient,
    private val chapterDao: org.readaloud.app.data.local.db.dao.ChapterDao,
) : ProgressReporter {

    /**
     * F3.7 (H6): ABS stores ONE book-absolute time. The player reports the
     * position within the current track, so the reported value is
     * `chapter.startOffsetMs + positionMs`, and the reported duration is the
     * BOOK duration (last chapter's offset + duration) — not the track's.
     * When the chapters are unknown (nothing cached), the raw position goes
     * out with duration 0: the server keeps its own duration, so the position
     * stays "unknown" and can never mark the book finished (M16).
     */
    override suspend fun report(bookId: String, chapterId: String, positionMs: Long, durationMs: Long) {
        val chapters = chapterDao
            .getChapters(bookId, org.readaloud.app.domain.model.BookSource.ABS_SERVER.name)
        val (bookAbsoluteMs, bookDurationMs) = absReportCoordinates(chapters, chapterId, positionMs)
        absClient.reportProgress(bookId, bookAbsoluteMs, bookDurationMs ?: 0L)
    }
}

/**
 * Pure coordinate half of [AbsProgressReporter.report]: the cached chapter
 * rows in [position] order, the playing [chapterId] and the player's
 * [positionMs] WITHIN that chapter come in; the book-absolute time and the
 * book duration (null = unknown, M16) go out.
 */
internal fun absReportCoordinates(
    chapters: List<org.readaloud.app.data.local.db.entity.ChapterEntity>,
    chapterId: String,
    positionMs: Long,
): Pair<Long, Long?> {
    val ordered = chapters.sortedBy { it.position }
    val current = ordered.firstOrNull { it.id == chapterId }
    val bookAbsoluteMs = (current?.startOffsetMs ?: 0L) + positionMs.coerceAtLeast(0)
    val bookDurationMs = ordered.lastOrNull()
        ?.let { it.startOffsetMs + (it.durationMs ?: 0L) }
        ?.takeIf { it > 0 }
    return bookAbsoluteMs to bookDurationMs
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ProgressReporterModule {

    @Binds
    @Singleton
    abstract fun bindProgressReporter(impl: AbsProgressReporter): ProgressReporter
}
