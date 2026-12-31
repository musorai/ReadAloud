// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.dao.ContinueRow
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity
import org.readaloud.app.data.local.toDomainOrNull
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.PlaybackRepository
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomPlaybackRepository @Inject constructor(
    private val playbackPositionDao: PlaybackPositionDao,
    private val bookDao: BookDao,
) : PlaybackRepository {

    override fun observePosition(bookId: String, source: BookSource): Flow<PlaybackPosition?> =
        playbackPositionDao.observe(bookId, source.name).map { it?.toDomain() }

    override suspend fun getPosition(bookId: String, source: BookSource): PlaybackPosition? =
        playbackPositionDao.get(bookId, source.name)?.toDomain()

    /**
     * The preservation save (design 4.1): a targeted UPDATE of the position
     * fields, INSERT OR IGNORE only for a never-played book. The removal mark
     * is never touched here - the periodic 5s save can never resurrect a
     * removed book. (Not a read-modify-write: it would race a concurrent
     * removal.)
     */
    override suspend fun savePosition(position: PlaybackPosition) {
        playbackPositionDao.savePreservingRemoval(
            PlaybackPositionEntity(
                bookId = position.bookId,
                bookSource = position.bookSource.name,
                chapterId = position.chapterId,
                positionMs = position.positionMs,
                updatedAt = position.updatedAt,
            )
        )
    }

    override suspend fun clearPosition(bookId: String, source: BookSource) {
        playbackPositionDao.delete(bookId, source.name)
    }

    override suspend fun getMostRecentPosition(): PlaybackPosition? =
        playbackPositionDao.getMostRecent()?.toDomain()

    override fun observeAllPositions(): Flow<List<PlaybackPosition>> =
        playbackPositionDao.observeAll().map { entities -> entities.mapNotNull { it.toDomain() } }

    override fun observeContinueListening(includeFinished: Boolean): Flow<List<ContinueItem>> =
        continueRows().map { rows ->
            rows.mapNotNull { it.toContinueItem() }
                .let { items -> if (includeFinished) items else items.filter { !it.isFinished } }
        }

    // --- Continue-listing removal & trash (design 4) ---
    //
    // The observations above stay UNFILTERED (design 4.2 consumer inventory):
    // the list surfaces (Home lane, Library rows) filter by removedAt, while
    // the planner, recommendation suppression, series page and discovery facet
    // keep seeing removed books - a removed finished book stays finished.

    override suspend fun removeFromContinue(bookId: String, source: BookSource) {
        playbackPositionDao.markRemoved(bookId, source.name, System.currentTimeMillis())
    }

    override suspend fun restoreFromContinue(bookId: String, source: BookSource) {
        playbackPositionDao.restore(bookId, source.name)
    }

    override suspend fun permanentlyDelete(bookId: String, source: BookSource) {
        playbackPositionDao.delete(bookId, source.name)
    }

    override fun observeTrashed(): Flow<List<PlaybackPosition>> =
        playbackPositionDao.observeTrashed().map { entities -> entities.mapNotNull { it.toDomain() } }

    override fun observeTrashedContinue(): Flow<List<ContinueItem>> =
        continueRows().map { rows ->
            // The SAME join/progress computation as the continue list (one
            // implementation, M18); the trash order is removal time (in-memory
            // over the one shared query).
            rows.filter { it.position.removedAt != null }
                .mapNotNull { it.toContinueItem() }
                .sortedByDescending { it.position.removedAt }
        }

    override suspend fun getMostRecentActivePosition(): PlaybackPosition? =
        playbackPositionDao.getMostRecentActive()?.toDomain()

    /**
     * Play-start stamp (review remediation plan F2.5): the service calls this
     * through the repository (never a DAO directly) when a queue is built.
     */
    override suspend fun touchLastPlayed(bookId: String, source: BookSource) {
        bookDao.touchLastPlayed(bookId, source.name, System.currentTimeMillis())
    }

    /**
     * The ONE continue-rows flow (M18): a single JOIN query backs both the
     * continue list and the trash list; distinctUntilChanged keeps identical
     * re-emissions (e.g. unrelated table invalidations) from fanning out to
     * every consumer.
     */
    private fun continueRows(): Flow<List<ContinueRow>> =
        playbackPositionDao.observeContinueRows().distinctUntilChanged()

    /**
     * Progress/finished from the JOIN row - the ONE implementation both list
     * surfaces share. Finished rule (Phase 8, settled): the position is in the
     * book's LAST chapter AND within 30s of that chapter's end; when the last
     * chapter's duration is unknown, the book's total duration is used
     * instead; when nothing is known, the book counts as unfinished.
     */
    private fun ContinueRow.toContinueItem(): ContinueItem? {
        val domainBook = book.toDomainOrNull() ?: return null
        val domainPosition = position.toDomain() ?: return null
        val chapterIndex = ((currentChapterPosition ?: 1) - 1).coerceAtLeast(0)
        // "Last chapter" compares POSITIONS of the VISIBLE rows (the JOIN
        // aggregates are is_stale = 0): stale kept-downloaded rows must not
        // push the last chapter past the real end (finding 6).
        val isLastChapter = currentChapterPosition != null &&
            currentChapterPosition == lastChapterPosition
        val endMs = currentChapterDurationMs ?: book.durationMs
        val isFinished = isLastChapter && endMs != null &&
            position.positionMs >= endMs - FINISHED_THRESHOLD_MS

        val progressFraction = if (chapterCount > 0 && currentChapterPosition != null) {
            val totalMs = totalDurationMs ?: 0L
            if (totalMs > 0) {
                (((beforeDurationMs ?: 0L) + position.positionMs).toFloat() / totalMs)
                    .coerceIn(0f, 1f)
            } else {
                null
            }
        } else {
            null
        }

        return ContinueItem(
            book = domainBook,
            position = domainPosition,
            chapterIndex = chapterIndex,
            chapterCount = chapterCount,
            progressFraction = progressFraction,
            isFinished = isFinished,
            remainingMs = fromCurrentMs?.let { total ->
                (total - position.positionMs.coerceIn(0L, currentChapterDurationMs ?: total)).coerceAtLeast(0)
            },
        )
    }

    private fun PlaybackPositionEntity.toDomain(): PlaybackPosition? {
        val storedSource = BookSource.fromStoredOrNull(bookSource) ?: return null
        return PlaybackPosition(
            bookId = bookId,
            bookSource = storedSource,
            chapterId = chapterId,
            positionMs = positionMs,
            updatedAt = updatedAt,
            removedAt = removedAt,
        )
    }

    private companion object {
        const val FINISHED_THRESHOLD_MS = 30_000L
    }
}