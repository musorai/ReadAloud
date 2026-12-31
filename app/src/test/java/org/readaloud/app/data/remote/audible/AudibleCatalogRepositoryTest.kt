// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.audible

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.domain.model.ExternalCatalogUnavailableException
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RatingScope

/**
 * The Audible adapter against sanitized shapes captured live 2026-12-13
 * (`response_groups=product_attrs,contributors,media,rating`). Decode
 * failures degrade to the typed unavailability ladder; nothing here may
 * fabricate data the API did not send.
 */
class AudibleCatalogRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: AudibleCatalogRepository
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val api = AudibleApi(json)
        api.useTestBaseUrl(server.url("/").toString())
        repository = AudibleCatalogRepository(api)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun successBody(total: Int = 2429) = """
        {"product_filters":[],"total_results":$total,"products":[
          {"asin":"B002V1OF70","title":"Dune","subtitle":"Book One in the Dune Chronicles",
           "authors":[{"asin":"B000APO5OM","name":"Frank Herbert"}],
           "narrators":[{"name":"Scott Brick"},{"name":"Orlagh Cassidy"}],
           "product_images":{"500":"https://m.media-amazon.com/images/I/41rrXYM-wHL._SL500_.jpg"},
           "merchandising_summary":"Set on the desert planet Arrakis...",
           "publisher_name":"Macmillan Audio","release_date":"2007-05-29",
           "runtime_length_min":1262,"format_type":"unabridged","language":"english",
           "rating":{"num_reviews":9089,"overall_distribution":{"average_rating":4.673553,"display_average_rating":"4.7","num_ratings":127399},
                     "performance_distribution":{"average_rating":4.578568,"num_ratings":109593}}},
          {"asin":"B002V57VRC","title":"The Master and Margarita"}
        ]}
    """.trimIndent()

    @Test
    fun seriesStartsWithTheSelectedVolumeBeyondPageOne() = runBlocking {
        val relations = (1..38).joinToString { number ->
            val asin = "B" + number.toString().padStart(9, '0')
            """{"asin":"$asin","relationship_to_product":"child","relationship_type":"series","sort":"$number"}"""
        }
        server.enqueue(MockResponse().setBody("""{"product":{"asin":"B00PG20IJ0","relationships":[$relations]}}"""))
        server.enqueue(MockResponse().setBody("""{"products":[
            {"asin":"B000000038","title":"Selected","series":[{"asin":"B00PG20IJ0","title":"Rivers"}]}
        ]}"""))
        val page = repository.series("GB", "B00PG20IJ0", null, "B000000038")
        assertEquals(1, page.page)
        assertEquals("Selected", page.listings.single().title)
        assertFalse(page.hasMore)
        server.takeRequest()
        val requested = server.takeRequest().requestUrl!!.queryParameter("asins")!!.split(',')
        assertEquals("B000000026", requested.first())
        assertEquals("B000000038", requested.last())
    }

    @Test
    fun seriesChecksBothSidesAndPreservesUnknownPositions() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"product":{"asin":"B00PG20IJ0","relationships":[
            {"asin":"B000000002","relationship_to_product":"child","relationship_type":"series","sort":"2"},
            {"asin":"B000000001","relationship_to_product":"child","relationship_type":"series","sort":"1"},
            {"asin":"B000000003","relationship_to_product":"child","relationship_type":"series","sort":"3"}
        ]}}"""))
        server.enqueue(MockResponse().setBody("""{"products":[
            {"asin":"B000000002","title":"Two","series":[{"asin":"B00PG20IJ0","title":"Rivers","sequence":""}]},
            {"asin":"B000000001","title":"One","series":[{"asin":"B00PG20IJ0","title":"Rivers","sequence":"1"}]},
            {"asin":"B000000003","title":"Unrelated","series":[]}
        ]}"""))
        val page = repository.series("GB", "B00PG20IJ0", 0)
        assertEquals(listOf("One", "Two"), page.listings.map { it.title })
        assertEquals(listOf("1", null), page.listings.map { it.series.single().position })
        assertFalse(page.hasMore)
    }

    @Test
    fun decodesTheLiveShapeWithAttributedRating() = runBlocking {
        server.enqueue(MockResponse().setBody(successBody()))

        val page = repository.search("dune", "US", page = 0)

        assertEquals(2, page.listings.size)
        val dune = page.listings.first()
        assertEquals("B002V1OF70", dune.listingId)
        assertEquals("Dune", dune.title)
        assertEquals("Frank Herbert", dune.author)
        assertEquals("Scott Brick, Orlagh Cassidy", dune.narrator)
        assertEquals("https://m.media-amazon.com/images/I/41rrXYM-wHL._SL500_.jpg", dune.coverUrl)
        assertEquals("https://www.audible.com/pd/B002V1OF70", dune.detailUrl)
        assertEquals("en", dune.language)
        val rating = dune.rating!!
        assertEquals(4.673553, rating.score, 1e-4)
        assertEquals(127399, rating.voteCount)
        assertEquals(5.0, rating.scale, 1e-9)
        assertEquals(RatingScope.RECORDING, rating.scope)
        assertEquals("overall", rating.dimension)
        // Price is unverified anonymously: never invented.
        assertNull(dune.price)
        assertNull(dune.currency)
        // Continuation is the provider's own verdict (page 0 of 2429/10).
        assertTrue(page.hasMore)
    }

    @Test
    fun gbStorefrontServesTheVerifiedUkHostAndLinkOut() = runBlocking {
        server.enqueue(MockResponse().setBody(successBody(total = 9)))

        val page = repository.search("dune", "GB", page = 2)

        val request = server.takeRequest()
        assertTrue(request.path!!.contains("page=2"))
        val dune = page.listings.first()
        assertEquals("https://www.audible.co.uk/pd/B002V1OF70", dune.detailUrl)
        // page 2 -> (3*10) >= 9 total: no verified continuation.
        assertFalse(page.hasMore)
    }

    @Test
    fun missingVoteCountKeepsTheScoreButCannotInfluenceRanking() = runBlocking {
        val body = """
            {"products":[{"asin":"B0001","title":"Solo","rating":
              {"overall_distribution":{"average_rating":4.1}}}],"total_results":1}
        """.trimIndent()
        server.enqueue(MockResponse().setBody(body))

        val page = repository.search("solo", "US", page = 0)

        val rating = page.listings.single().rating!!
        assertEquals(4.1, rating.score, 1e-9)
        assertNull(rating.voteCount)
    }

    @Test
    fun emptyResultsIsAHonestNoMatchPage() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"products":[],"total_results":0}"""))

        val page = repository.search("zzz-no-such-work", "US", page = 0)

        assertTrue(page.listings.isEmpty())
        assertFalse(page.hasMore)
    }

    @Test
    fun httpErrorDegradesToTheTypedException() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))

        val error = runCatching { repository.search("dune", "US", page = 0) }
            .exceptionOrNull()

        assertTrue(error is ExternalCatalogUnavailableException)
        assertEquals(ExternalProviderId.AUDIBLE, (error as ExternalCatalogUnavailableException).provider)
    }

    @Test
    fun malformedBodyDegradesWithoutCrashing() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"products":[ {"asin": 12 }"""))

        val error = runCatching { repository.search("dune", "US", page = 0) }
            .exceptionOrNull()

        assertTrue(error is ExternalCatalogUnavailableException)
    }

    @Test
    fun unsupportedStorefrontFailsBeforeAnyRequest() = runBlocking {
        val error = runCatching { repository.search("dune", "RU", page = 0) }
            .exceptionOrNull()

        assertTrue(error is ExternalCatalogUnavailableException)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun requestsCarryNoCookies() = runBlocking {
        server.enqueue(MockResponse().setBody(successBody()))
        repository.search("dune", "US", page = 0)
        val request = server.takeRequest()
        assertNull(request.getHeader("Cookie"))
        assertNull(request.getHeader("Cookie2"))
    }
}
