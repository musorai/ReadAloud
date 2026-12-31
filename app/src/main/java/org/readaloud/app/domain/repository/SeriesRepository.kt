// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.SeriesBookEntry
import org.readaloud.app.domain.model.TrackedSeries
import org.readaloud.app.domain.model.WorkState

/**
 * Local series tracking over Room (plan Task 13.1): ordered membership with
 * verbatim position labels, provider-scoped identity, and work-level
 * read-elsewhere state that stays separate from playback progress.
 */
interface SeriesRepository {
    fun observeSeries(): Flow<List<TrackedSeries>>
    suspend fun get(id: String): TrackedSeries?
    suspend fun upsertSeries(series: TrackedSeries)
    suspend fun deleteSeries(id: String)

    fun observeBooks(seriesId: String): Flow<List<SeriesBookEntry>>
    /** Replaces the membership of one series with the provider-ordered list. */
    suspend fun replaceBooks(seriesId: String, entries: List<SeriesBookEntry>)
    /** Upserts one membership (derived from book metadata); never touches siblings. */
    suspend fun upsertBook(entry: SeriesBookEntry)
    suspend fun bookEntry(seriesId: String, bookId: String, bookSource: String): SeriesBookEntry?

    fun observeWorkStates(): Flow<List<WorkState>>
    suspend fun getWorkState(workKey: String): WorkState?
    suspend fun clearWorkRead(workKey: String)
    suspend fun setWorkRead(workKey: String, read: Boolean)
}