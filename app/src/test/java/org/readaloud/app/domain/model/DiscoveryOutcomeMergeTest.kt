// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The paginated-outcome merge (the field-reported contradiction): a source
 * whose books are already on screen must never be reported unavailable by a
 * later page's failure, and a real failure (no page succeeded) must still be
 * reported.
 */
class DiscoveryOutcomeMergeTest {

    private fun ok(source: BookSource) = SourceOutcome(source, SourceStatus.OK)
    private fun failed(source: BookSource, detail: String = "timed out") =
        SourceOutcome(source, SourceStatus.TIMED_OUT, detail)

    @Test
    fun aSucceededSourceIsNeverReportedUnavailableByALaterPage() {
        // Page 0: all sources OK (their books are on screen). Page 1: IA
        // times out. The union keeps IA searched - the banner must not claim
        // "Internet Archive unavailable" beside Internet Archive results.
        val previous = listOf(ok(BookSource.LIBRIVOX), ok(BookSource.INTERNET_ARCHIVE), ok(BookSource.AKNINGA))
        val page = listOf(ok(BookSource.LIBRIVOX), failed(BookSource.INTERNET_ARCHIVE), ok(BookSource.AKNINGA))
        val merged = mergePageOutcomes(previous, page)
        assertEquals(3, merged.size)
        assertEquals(SourceStatus.OK, merged[1].status)
        val results = DiscoveryResults(outcomes = merged)
        assertFalse("no source reported unavailable", results.partial)
        assertEquals(3, results.searched.size)
    }

    @Test
    fun aRecoveredSourceTurnsAvailable() {
        val previous = listOf(failed(BookSource.INTERNET_ARCHIVE))
        val page = listOf(ok(BookSource.INTERNET_ARCHIVE))
        val merged = mergePageOutcomes(previous, page)
        assertEquals(SourceStatus.OK, merged[0].status)
    }

    @Test
    fun persistentFailureKeepsTheNewestDetail() {
        val previous = listOf(failed(BookSource.INTERNET_ARCHIVE, "unavailable"))
        val page = listOf(failed(BookSource.INTERNET_ARCHIVE, "timed out"))
        val merged = mergePageOutcomes(previous, page)
        assertEquals(SourceStatus.TIMED_OUT, merged[0].status)
        assertEquals("timed out", merged[0].detail)
        val results = DiscoveryResults(outcomes = merged)
        assertTrue(results.partial)
        assertTrue(results.allFailed)
    }

    @Test
    fun newSourcesJoinAndOrderIsPreserved() {
        val previous = listOf(ok(BookSource.LIBRIVOX))
        val page = listOf(ok(BookSource.INTERNET_ARCHIVE), ok(BookSource.AKNINGA))
        val merged = mergePageOutcomes(previous, page)
        assertEquals(
            listOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE, BookSource.AKNINGA),
            merged.map { it.source },
        )
    }

    @Test
    fun unsupportedStatusDoesNotMaskAnEarlierSuccess() {
        // A genre routed away from a source reports UNSUPPORTED; the union
        // keeps the source's earlier success honest.
        val previous = listOf(ok(BookSource.AKNINGA))
        val page = listOf(SourceOutcome(BookSource.AKNINGA, SourceStatus.UNSUPPORTED, "genre-unsupported"))
        val merged = mergePageOutcomes(previous, page)
        assertEquals(SourceStatus.OK, merged[0].status)
    }
}