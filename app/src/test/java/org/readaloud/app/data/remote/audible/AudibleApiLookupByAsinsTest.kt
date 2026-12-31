// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.audible

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class AudibleApiLookupByAsinsTest {

    private lateinit var server: MockWebServer
    private lateinit var api: AudibleApi

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = AudibleApi(Json { ignoreUnknownKeys = true })
        api.useTestBaseUrl(server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun validLookupCleansAsinsAndMapsProducts() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"products":[
                    {"asin":"B0TEST0001","title":"Dune"},
                    {"asin":"B0TEST0002","title":"Dune Messiah"}
                ]}""",
            ),
        )

        val products = api.lookupByAsins(
            "US",
            listOf(" B0TEST0001 ", "abc", "B0TEST0001", "B0TEST0002"),
        )

        assertEquals(listOf("B0TEST0001", "B0TEST0002"), products.map { it.asin })
        assertEquals(listOf("Dune", "Dune Messiah"), products.map { it.title })
        val request = server.takeRequest()
        assertEquals("/1.0/catalog/products", request.requestUrl?.encodedPath)
        assertEquals("B0TEST0001,B0TEST0002", request.requestUrl?.queryParameter("asins"))
        assertEquals("25", request.requestUrl?.queryParameter("num_results"))
        assertTrue(request.requestUrl?.queryParameter("response_groups")?.contains("rating") == true)
    }

    @Test
    fun invalidOnlyAsinsReturnEmptyWithoutAnyHttpRequest() = runBlocking {
        val products = api.lookupByAsins("US", listOf("", "abc", "<script>"))

        assertTrue(products.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun lookupCapsOneRequestAtTwentyFiveDistinctValidAsins() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"products":[]}"""))
        val asins = (0 until 30).map { "B0%08d".format(it) }

        api.lookupByAsins("GB", asins)

        val requested = server.takeRequest().requestUrl?.queryParameter("asins")?.split(",").orEmpty()
        assertEquals(asins.take(25), requested)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun nonSuccessfulLookupThrowsCatalogHttpExceptionWithStatus() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"products":[]}"""))

        try {
            api.lookupByAsins("US", listOf("B0TEST0001"))
            fail("Expected AudibleCatalogHttpException")
        } catch (e: AudibleApi.AudibleCatalogHttpException) {
            assertEquals(503, e.code)
        }
        assertEquals(1, server.requestCount)
    }
}
