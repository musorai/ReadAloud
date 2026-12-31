// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.PlaybackRepository

class StubPlaybackRepository : PlaybackRepository {
    private val recordedPositions = MutableStateFlow<List<PlaybackPosition>>(emptyList())
    private val recordedItems = MutableStateFlow<List<ContinueItem>>(emptyList())
    var positions: List<PlaybackPosition>
        get() = recordedPositions.value
        set(value) { recordedPositions.value = value }
    var continueItems: List<ContinueItem>
        get() = recordedItems.value
        set(value) { recordedItems.value = value }

    override fun observePosition(
        bookId: String,
        source: BookSource,
    ): Flow<PlaybackPosition?> =
        flowOf(positions.firstOrNull { it.bookId == bookId && it.bookSource == source })

    override suspend fun getPosition(
        bookId: String,
        source: BookSource,
    ): PlaybackPosition? =
        positions.firstOrNull { it.bookId == bookId && it.bookSource == source }

    override suspend fun savePosition(position: PlaybackPosition) {}
    override suspend fun clearPosition(
        bookId: String,
        source: BookSource,
    ) {}

    override suspend fun getMostRecentPosition():
        PlaybackPosition? = positions.maxByOrNull { it.updatedAt }

    override fun observeAllPositions():
        Flow<List<PlaybackPosition>> = recordedPositions

    override fun observeContinueListening(
        includeFinished: Boolean,
    ): Flow<List<ContinueItem>> =
        recordedItems.map { items -> if (includeFinished) items else items.filter { !it.isFinished } }

    override suspend fun removeFromContinue(
        bookId: String,
        source: BookSource,
    ) {}
    override suspend fun restoreFromContinue(
        bookId: String,
        source: BookSource,
    ) {}
    override suspend fun permanentlyDelete(
        bookId: String,
        source: BookSource,
    ) {}
    override fun observeTrashed():
        Flow<List<PlaybackPosition>> = flowOf(emptyList())
    override fun observeTrashedContinue():
        Flow<List<ContinueItem>> = flowOf(emptyList())
    override suspend fun getMostRecentActivePosition():
        PlaybackPosition? = positions
        .filter { it.removedAt == null }
        .maxByOrNull { it.updatedAt }
    override suspend fun touchLastPlayed(bookId: String, source: BookSource) {}
}
