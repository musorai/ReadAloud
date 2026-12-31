// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SeriesBookEntry
import org.readaloud.app.domain.model.TrackedSeries

/**
 * Maps the ABS series reuse surface (plan Task 13.2) onto the local series
 * model. Identity is provider-scoped (ABS_SERVER + series id); sequence
 * labels stay verbatim - the server orders by CAST(sequence) and the client
 * preserves the delivered order without re-deriving anything.
 */
object AbsSeriesMapper {

    fun trackedSeries(series: AbsSeriesOld): TrackedSeries = TrackedSeries(
        id = TrackedSeries.idFor(BookSource.ABS_SERVER, series.id),
        source = BookSource.ABS_SERVER,
        externalId = series.id,
        name = series.name,
        updatedAt = System.currentTimeMillis(),
    )

    fun seriesFromList(response: AbsSeriesListResponse): List<TrackedSeries> =
        response.results
            .filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .map(::trackedSeries)

    /**
     * Ordered membership from the items a series filter returned: the server
     * already ordered them (CAST sequence, nulls last), so the delivered order
     * is the membership order. Each book's own sequence label is read from its
     * media metadata; a missing label is unknown (null), never invented.
     */
    fun orderedEntries(series: AbsSeriesOld, items: List<AbsItem>): List<SeriesBookEntry> {
        val seriesId = TrackedSeries.idFor(BookSource.ABS_SERVER, series.id)
        return items.mapIndexed { index, item ->
            val meta = item.media?.metadata ?: item.mediaMetadata
            val sequence = meta?.series?.firstOrNull { !it.sequence.isNullOrBlank() }?.sequence
                ?: meta?.series?.firstOrNull()?.sequence
            SeriesBookEntry(
                seriesId = seriesId,
                bookId = item.id,
                bookSource = BookSource.ABS_SERVER,
                position = sequence,
                orderIndex = index,
            )
        }
    }
}