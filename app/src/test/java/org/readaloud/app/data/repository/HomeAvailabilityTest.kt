// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.readaloud.app.domain.model.*
import org.readaloud.app.domain.repository.DiscoveryRepository

class HomeAvailabilityTest {
    private val sources = setOf(BookSource.LIBRIVOX, BookSource.AKNINGA, BookSource.ABS_SERVER)
    private val calls = mutableListOf<DiscoveryQuery>()
    private var active = 0
    private var peak = 0
    private var outcome = SourceStatus.OK
    private var hit = false
    private val lookup = HomeAvailability(object : DiscoveryRepository {
        override suspend fun enabledSources() = sources.toList()
        override suspend fun search(query: DiscoveryQuery): DiscoveryResults {
            calls += query
            val source = query.sources.single()
            peak = maxOf(peak, ++active)
            delay(100)
            active--
            return DiscoveryResults(
                books = if (hit) listOf(Book("match", source, query.text, "Writer"),
                    Book("other", source, query.text, "Different Author")) else emptyList(),
                outcomes = listOf(SourceOutcome(source, outcome)),
            )
        }
    })

    private fun chart(n: Int, market: String = "GB") = PopularRanking.Ranked.ChartRanked(
        ExternalListing(ExternalProviderId.AUDIBLE, market, "listing$n", "Volume $n", "Writer", null,
            null, "https://example.invalid/$n", null, null, null, "en"),
        PopularRanking.Measure.AUDIBLE_BESTSELLERS, n - 1,
    )

    @Test
    fun fiveDistinctPublicSeedsAcrossShelvesBoundConcurrencyAndNeverQueryPrivateServer() = runTest {
        val charts = (6 downTo 1).map { chart(it) } +
            chart(1).copy(measure = PopularRanking.Measure.AUDIBLE_TOP_RATED)
        lookup.check(charts, sources) { 100 }
        assertEquals(10, calls.size)
        assertEquals(2, peak)
        assertTrue(calls.none { BookSource.ABS_SERVER in it.sources || it.includeEntities })
        assertEquals((1..5).map { "Volume $it" }, calls.map { it.text }.distinct())
        lookup.check(charts, sources) { 110 }
        assertEquals(10, calls.size)
        lookup.check(charts, sources) { 400_000 }
        assertEquals(20, calls.size)
    }

    @Test
    fun localFirstAndForegroundJoinDoNotRepeatTheRequest() = runTest {
        val gb = chart(1)
        val local = Book("download", BookSource.LIBRIVOX, "Volume 1", "Writer")
        assertEquals(listOf(local), lookup.check(listOf(gb), sources, listOf(local))[gb.listing])
        assertTrue(calls.isEmpty())
        hit = true
        val job = launch { lookup.check(listOf(gb), sources) { 5 } }
        delay(10)
        val shared = lookup.observed(gb.listing, sources) { 15 }
        job.join()
        assertEquals(2, calls.size)
        assertEquals(sources - BookSource.ABS_SERVER, shared.keys)
        assertTrue(shared.values.all { it.single().id == "match" })
    }

    @Test
    fun timeoutsRetryAndCandidatesAreScopedByMarketSourceAndEdition() = runTest {
        val gb = chart(1)
        val us = chart(1, "US")
        outcome = SourceStatus.TIMED_OUT
        lookup.check(listOf(gb), sources) { 50 }
        outcome = SourceStatus.OK
        hit = true
        lookup.check(listOf(gb), sources) { 100 }
        assertEquals(4, calls.size)
        assertEquals("match", lookup.candidates(gb.listing, listOf(BookSource.LIBRIVOX), 101).single().id)
        assertTrue(lookup.candidates(us.listing, sources, 101).isEmpty())
        assertTrue(lookup.candidates(gb.listing, emptyList(), 101).isEmpty())
        assertTrue(lookup.candidates(gb.listing.copy(listingId = "another"), sources, 101).isEmpty())
        assertTrue(lookup.candidates(gb.listing, sources, 2_000_000).isEmpty())
    }
}
