// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.audible

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.domain.model.ExternalCatalogUnavailableException
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking

/**
 * The Audible chart adapter against sanitized shapes captured live
 * 2026-12-14 (`products_sort_by=BestSellers` / `AvgRating`, verified 200
 * anonymously on api.audible.{com,co.uk} with the app's response groups).
 * A failed chart degrades to absence — never a fabricated row.
 */
class AudibleChartRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: AudibleChartRepository
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val api = AudibleApi(json)
        api.useTestBaseUrl(server.url("/").toString())
        repository = AudibleChartRepository(api)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun chartBody(vararg titles: String) = buildString {
        append("""{"total_results":70263,"products":[""")
        titles.forEachIndexed { index, title ->
            if (index > 0) append(",")
            append(
                """
                {"asin":"B0CHART$index","title":"$title",
                 "authors":[{"name":"Author $index"}],
                 "narrators":[{"name":"Narrator $index"}],
                 "rating":{"overall_distribution":{"average_rating":4.8,"num_ratings":${100 + index}}}}
                """.trimIndent(),
            )
        }
        append("]}")
    }

    @Test
    fun fetchesBothChartsAsFeedLevelMeasures() = runBlocking {
        server.enqueue(MockResponse().setBody(chartBody("Bestseller One", "Bestseller Two")))
        server.enqueue(MockResponse().setBody(chartBody("Top Rated One")))

        val charts = repository.charts("US")

        assertEquals(2, charts.size)
        assertEquals(PopularRanking.Measure.AUDIBLE_BESTSELLERS, charts[0].measure)
        assertEquals(listOf("Bestseller One", "Bestseller Two"), charts[0].listings.map { it.title })
        assertEquals(PopularRanking.Measure.AUDIBLE_TOP_RATED, charts[1].measure)
        assertEquals(listOf("Top Rated One"), charts[1].listings.map { it.title })
        // The rows carry the provider's own published rating as evidence.
        val rated = charts[1].listings.single().rating!!
        assertEquals(4.8, rated.score, 1e-9)
        assertEquals(100, rated.voteCount)
        // Nothing is invented: price stays unverified-absent.
        assertNull(charts[0].listings.first().price)
    }

    @Test
    fun audibleZeroVotePlaceholderDoesNotBecomeARecordingRating() = runBlocking {
        val raw = chartBody("Unrated bestseller").replace("4.8", "0.0").replace("100", "0")
        server.enqueue(MockResponse().setBody(raw))
        server.enqueue(MockResponse().setBody(chartBody("Rated audiobook")))
        val charts = repository.charts("GB")
        assertNull(charts.first().listings.single().rating)
        assertEquals(100, charts.last().listings.single().rating?.voteCount)
    }

    @Test
    fun keepsReleaseDatesAndOriginalPositionsDespiteUnmappableProducts() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"products":[
            {"asin":"skipped"},
            {"asin":"next","title":"In High Places","release_date":"2027-07-06"},
            {"asin":"unknown","title":"Missing date","release_date":"2025-02-31"}
        ]}"""))
        server.enqueue(MockResponse().setBody(chartBody()))
        val chart = repository.charts("GB").single()
        assertEquals(1, chart.sourcePositions["next"])
        assertEquals(java.time.LocalDate.of(2027, 7, 6), chart.listings.first().releaseDate)
        assertNull(chart.listings.last().releaseDate)
    }

    @Test
    fun chartRequestsAreQuerylessSortParameterizedAndCookieFree() = runBlocking {
        server.enqueue(MockResponse().setBody(chartBody("A")))
        server.enqueue(MockResponse().setBody(chartBody("B")))

        repository.charts("GB")

        val first = server.takeRequest()
        assertTrue(first.path!!.contains("products_sort_by=BestSellers"))
        assertTrue(first.path!!.contains("num_results=50"))
        assertTrue(!first.path!!.contains("keywords"))
        assertTrue(!first.path!!.contains("page="))
        val second = server.takeRequest()
        assertTrue(second.path!!.contains("products_sort_by=AvgRating"))
        assertTrue(second.path!!.contains("num_results=25"))
        assertTrue(!second.path!!.contains("page="))
        assertNull(first.getHeader("Cookie"))
        assertNull(second.getHeader("Cookie"))
    }

    @Test
    fun oneFailedChartDegradesToAbsenceTheOtherStillLands() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody(chartBody("Survivor")))

        val charts = repository.charts("US")

        assertEquals(1, charts.size)
        assertEquals(PopularRanking.Measure.AUDIBLE_TOP_RATED, charts.single().measure)
        assertEquals(listOf("Survivor"), charts.single().listings.map { it.title })
    }

    @Test
    fun bothChartsFailedYieldAnEmptyHonestComposition() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody("""not json"""))

        val charts = repository.charts("US")

        assertTrue(charts.isEmpty())
    }

    @Test
    fun unsupportedStorefrontFailsBeforeAnyRequest() = runBlocking {
        val error = runCatching { repository.charts("RU") }.exceptionOrNull()

        assertTrue(error is ExternalCatalogUnavailableException)
        assertEquals(ExternalProviderId.AUDIBLE, (error as ExternalCatalogUnavailableException).provider)
        assertEquals(0, server.requestCount)
    }
}
