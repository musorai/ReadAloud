package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity
import org.readaloud.app.data.local.toDomain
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
    private val chapterDao: ChapterDao,
) : PlaybackRepository {

    override fun observePosition(bookId: String, source: BookSource): Flow<PlaybackPosition?> =
        kotlinx.coroutines.flow.flow {
            emit(getPosition(bookId, source))
        }

    override suspend fun getPosition(bookId: String, source: BookSource): PlaybackPosition? =
        playbackPositionDao.get(bookId, source.name)?.toDomain()

    override suspend fun savePosition(position: PlaybackPosition) {
        playbackPositionDao.upsert(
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
        playbackPositionDao.observeAll().map { entities -> entities.map { it.toDomain() } }

    override fun observeContinueListening(includeFinished: Boolean): Flow<List<ContinueItem>> =
        playbackPositionDao.observeAll().map { entities ->
            entities
                .sortedByDescending { it.updatedAt }
                .mapNotNull { entity -> buildContinueItem(entity) }
                .let { items -> if (includeFinished) items else items.filter { !it.isFinished } }
        }

    /**
     * Joins a position with its book and chapters to compute chapter index,
     * overall progress, and the finished flag. Returns null when the book row
     * is missing (e.g. cache cleared).
     *
     * Finished rule (Phase 8, settled): the position is in the book's LAST
     * chapter AND within 30s of that chapter's end; when the last chapter's
     * duration is unknown, the book's total duration is used instead; when
     * nothing is known, the book counts as unfinished.
     */
    private suspend fun buildContinueItem(entity: PlaybackPositionEntity): ContinueItem? {
        val bookEntity = bookDao.getById(entity.bookId, entity.bookSource) ?: return null
        val chapters = chapterDao.getChapters(entity.bookId, entity.bookSource)
        val chapterIndex = chapters.indexOfFirst { it.id == entity.chapterId }
        val lastChapter = chapters.maxByOrNull { it.position }

        val isFinished = if (lastChapter != null && entity.chapterId == lastChapter.id) {
            val endMs = lastChapter.durationMs
                ?: bookEntity.durationMs // fall back to total book duration
            endMs != null && entity.positionMs >= endMs - FINISHED_THRESHOLD_MS
        } else {
            false
        }

        val progressFraction = if (chapters.isNotEmpty() && chapterIndex >= 0) {
            val totalMs = chapters.sumOf { it.durationMs ?: 0L }
            if (totalMs > 0) {
                val beforeMs = chapters.filter { it.position < (chapters[chapterIndex].position) }
                    .sumOf { it.durationMs ?: 0L }
                ((beforeMs + entity.positionMs).toFloat() / totalMs).coerceIn(0f, 1f)
            } else {
                null
            }
        } else {
            null
        }

        return ContinueItem(
            book = bookEntity.toDomain(),
            position = entity.toDomain(),
            chapterIndex = if (chapterIndex >= 0) chapterIndex else 0,
            chapterCount = chapters.size,
            progressFraction = progressFraction,
            isFinished = isFinished,
        )
    }

    private fun PlaybackPositionEntity.toDomain() = PlaybackPosition(
        bookId = bookId,
        bookSource = BookSource.fromStored(bookSource),
        chapterId = chapterId,
        positionMs = positionMs,
        updatedAt = updatedAt,
    )

    private companion object {
        const val FINISHED_THRESHOLD_MS = 30_000L
    }
}