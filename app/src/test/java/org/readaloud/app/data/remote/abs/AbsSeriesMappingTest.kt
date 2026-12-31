// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.BookSource

/**
 * Task 13.2: ABS series responses map onto the local series model. The
 * recorded fixture covers the live envelope; membership fixtures use the
 * source-verified metadata shapes (series links with verbatim sequence).
 */
class AbsSeriesMappingTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun recordedSeriesListFixtureParses() {
        val response = json.decodeFromString<AbsSeriesListResponse>(
            File("src/test/fixtures/abs/series_list.json").readText(),
        )
        // The test library has no series; the envelope must still parse.
        assertTrue(AbsSeriesMapper.seriesFromList(response).isEmpty())
    }

    @Test
    fun seriesListMapsToProviderScopedIdentity() {
        val response = json.decodeFromString<AbsSeriesListResponse>(
            """{"results":[{"id":"s1","name":"Test Series"},{"id":"","name":"No Id"},{"id":"s3","name":""}],"total":3}""",
        )
        val series = AbsSeriesMapper.seriesFromList(response)
        assertEquals(1, series.size)
        assertEquals(BookSource.ABS_SERVER, series[0].source)
        assertEquals("s1", series[0].externalId)
        assertEquals("ABS_SERVER:s1", series[0].id)
    }

    @Test
    fun orderedEntriesKeepServerOrderAndVerbatimSequences() {
        val items = json.decodeFromString<List<AbsItem>>(
            """
            [
              {"id":"b1","media":{"metadata":{"title":"One","series":[{"id":"s1","name":"Test Series","sequence":"1"}]}}},
              {"id":"b2","media":{"metadata":{"title":"Two","series":[{"id":"s1","name":"Test Series","sequence":"1.5"}]}}},
              {"id":"b3","media":{"metadata":{"title":"Three","series":[]}}}
            ]
            """.trimIndent(),
        )
        val series = AbsSeriesOld(id = "s1", name = "Test Series")
        val entries = AbsSeriesMapper.orderedEntries(series, items)
        assertEquals(3, entries.size)
        // Delivered order is the membership order; labels stay verbatim.
        assertEquals(listOf("b1", "b2", "b3"), entries.map { it.bookId })
        assertEquals(listOf("1", "1.5", null), entries.map { it.position })
        assertEquals(listOf(0, 1, 2), entries.map { it.orderIndex })
        assertTrue(entries.all { it.seriesId == "ABS_SERVER:s1" })
        assertTrue(entries.all { it.bookSource == BookSource.ABS_SERVER })
    }

    @Test
    fun missingMetadataYieldsUnknownPositionNotNullGuess() {
        val items = listOf(AbsItem(id = "b9"))
        val entries = AbsSeriesMapper.orderedEntries(AbsSeriesOld(id = "s1", name = "X"), items)
        assertEquals(1, entries.size)
        assertNull(entries[0].position)
    }
}