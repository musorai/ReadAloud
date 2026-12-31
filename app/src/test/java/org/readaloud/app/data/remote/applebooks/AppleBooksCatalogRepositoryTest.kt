// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.applebooks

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

/**
 * The Apple Books adapter against sanitized shapes captured live 2026-12-13
 * (US and GB storefronts). No rating fields exist in this API and none are
 * invented; a listing without a verified books.apple.com link-out is dropped.
 */
class AppleBooksCatalogRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: AppleBooksCatalogRepository
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val api = AppleBooksApi(json)
        api.useTestBaseUrl(server.url("/").toString())
        repository = AppleBooksCatalogRepository(api)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun successBody() = """
        {"resultCount":2,"results":[
          {"wrapperType":"audiobook","collectionId":1442046673,"artistName":"Frank Herbert",
           "collectionName":"Dune","collectionViewUrl":"https://books.apple.com/gb/audiobook/dune/id1442046673?uo=4",
           "artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/Music122/v4/6a/c7/3a/x/100x100bb.jpg",
           "collectionPrice":27.99,"currency":"GBP","releaseDate":"2007-05-29T07:00:00Z",
           "primaryGenreName":"Sci-Fi & Fantasy","country":"GBR"},
          {"wrapperType":"audiobook","collectionId":6829803968,"artistName":"Frank Herbert",
           "collectionName":"Dune (new recording)","collectionViewUrl":"https://books.apple.com/gb/audiobook/dune/id6829803968",
           "collectionPrice":27.99,"currency":"GBP","primaryGenreName":"Sci-Fi & Fantasy"}
        ]}
    """.trimIndent()

    @Test
    fun decodesTheLiveShapeWithVerifiedLinkOuts() = runBlocking {
        server.enqueue(MockResponse().setBody(successBody()))

        val page = repository.search("dune", "GB", page = 0)

        assertEquals(2, page.listings.size)
        val dune = page.listings.first()
        assertEquals("1442046673", dune.listingId)
        assertEquals("Frank Herbert", dune.author)
        // Narrator is not published by this API: honestly unavailable.
        assertNull(dune.narrator)
        assertEquals("https://books.apple.com/gb/audiobook/dune/id1442046673?uo=4", dune.detailUrl)
        assertEquals(27.99, dune.price!!, 1e-9)
        assertEquals("GBP", dune.currency)
        // No rating fields exist in this API.
        assertNull(dune.rating)
        assertNull(dune.language)
        assertTrue(dune.coverUrl!!.startsWith("https://"))
        // A partial page is the honest end of the continuation.
        assertFalse(page.hasMore)
    }

    @Test
    fun continuationUsesTheDocumentedOffset() = runBlocking {
        server.enqueue(MockResponse().setBody(successBody()))
        repository.search("dune", "GB", page = 2)
        val request = server.takeRequest()
        assertTrue(request.path!!.contains("offset=50"))
        assertTrue(request.path!!.contains("country=GB"))
        assertTrue(request.path!!.contains("media=audiobook"))
    }

    @Test
    fun fullPageSignalsPossibleContinuation() = runBlocking {
        val full = buildString {
            append("""{"resultCount":25,"results":[""")
            repeat(25) { index ->
                if (index > 0) append(",")
                append(
                    """{"collectionId":${1000 + index},"collectionName":"Title $index",""" +
                        """"collectionViewUrl":"https://books.apple.com/us/audiobook/t/id${1000 + index}"}""",
                )
            }
            append("]}")
        }
        server.enqueue(MockResponse().setBody(full))

        val page = repository.search("titles", "US", page = 0)

        assertEquals(25, page.listings.size)
        assertTrue(page.hasMore)
    }

    @Test
    fun listingWithoutVerifiedHttpsLinkOutIsDropped() = runBlocking {
        val body = """
            {"resultCount":1,"results":[{"collectionId":42,"collectionName":"No Url",
             "collectionViewUrl":"http://books.apple.com/us/audiobook/x/id42"}]}
        """.trimIndent()
        server.enqueue(MockResponse().setBody(body))

        val page = repository.search("no url", "US", page = 0)

        assertTrue(page.listings.isEmpty())
    }

    @Test
    fun httpErrorDegradesToTheTypedException() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))

        val error = runCatching { repository.search("dune", "US", page = 0) }.exceptionOrNull()

        assertTrue(error is ExternalCatalogUnavailableException)
        assertEquals(ExternalProviderId.APPLE_BOOKS, (error as ExternalCatalogUnavailableException).provider)
    }

    @Test
    fun ruStorefrontIsNeverQueried() = runBlocking {
        val error = runCatching { repository.search("dune", "RU", page = 0) }.exceptionOrNull()

        assertTrue(error is ExternalCatalogUnavailableException)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun requestsCarryNoCookies() = runBlocking {
        server.enqueue(MockResponse().setBody(successBody()))
        repository.search("dune", "GB", page = 0)
        val request = server.takeRequest()
        assertNull(request.getHeader("Cookie"))
    }
}
