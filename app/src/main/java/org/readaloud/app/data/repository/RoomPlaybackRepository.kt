package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.PlaybackRepository
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomPlaybackRepository @Inject constructor(
    private val playbackPositionDao: PlaybackPositionDao,
) : PlaybackRepository {

    override fun observePosition(bookId: String, source: BookSource): Flow<PlaybackPosition?> =
        kotlinx.coroutines.flow.flow {
            // Simple polling-free approach: expose via a one-shot suspend read is enough
            // for resume (positions change while playing; the player owns live position).
            emit(getPosition(bookId, source))
        }.map { it }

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

    private fun PlaybackPositionEntity.toDomain() = PlaybackPosition(
        bookId = bookId,
        bookSource = BookSource.fromStored(bookSource),
        chapterId = chapterId,
        positionMs = positionMs,
        updatedAt = updatedAt,
    )
}