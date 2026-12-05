package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.PlaybackPosition

interface PlaybackRepository {
    fun observePosition(bookId: String, source: org.readaloud.app.domain.model.BookSource): Flow<PlaybackPosition?>

    suspend fun getPosition(bookId: String, source: org.readaloud.app.domain.model.BookSource): PlaybackPosition?

    suspend fun savePosition(position: PlaybackPosition)

    suspend fun clearPosition(bookId: String, source: org.readaloud.app.domain.model.BookSource)

    /** Last-played book across all sources, for cold-open restore (Task 3.6). */
    suspend fun getMostRecentPosition(): PlaybackPosition?

    /** All saved positions, for library resume info. */
    fun observeAllPositions(): Flow<List<PlaybackPosition>>
}