// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.yandex

import java.io.File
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

/**
 * Yandex provider design 5, plan Y1.4/R17: the persisted-query contract.
 *
 * - The `Search` constant is BYTE-IDENTICAL to the Y0-captured whitelisted
 *   text (`query_search.graphql`): a local-drift guard only - it detects
 *   accidental reformatting of the constant, never remote whitelist changes
 *   (those surface at runtime as GraphQL errors, tested here too).
 * - GraphQL errors at HTTP 200 (the whitelist rejection shape) raise the
 *   unavailable exception: the federation reports FAILED, never a crash.
 * - Malformed bodies raise unavailable.
 */
class YandexGraphQlClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: YandexGraphQlClient
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        client = YandexGraphQlClient(
            server.url("/").toString().trimEnd('/'),
            YandexHttpClient(),
            json,
        )
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun fixture(name: String) = File("src/test/fixtures/yandex/$name").readText()

    @Test
    fun `search query constant is byte-identical to the Y0 whitelisted capture`() {
        val expected = fixture("query_search.graphql")
        assertEquals(expected, client.searchQuery)
    }

    @Test
    fun `search posts the persisted query and parses the live response fixture`() {
        runBlocking {
            server.enqueue(MockResponse().setBody(fixture("search_response.json")))
            val result = client.search("Мастер и Маргарита")
            val audiobooks = result.page.filter { it.typeName == "AudioBook" }
            assertTrue(audiobooks.isNotEmpty())
            assertEquals("VTVT8GzC", audiobooks.first().book?.uuid)
            assertEquals("Мастер и Маргарита", audiobooks.first().book?.name)
            assertTrue(audiobooks.first().narrators.isNotEmpty())
            // The request carried the byte-identical query text.
            val recorded = server.takeRequest()
            val sent = json.decodeFromString(
                org.readaloud.app.data.remote.yandex.dto.YandexGraphQlRequest.serializer(),
                recorded.body.readUtf8(),
            )
            assertEquals(fixture("query_search.graphql"), sent.query)
            assertEquals("Search", sent.operationName)
            assertEquals("AUDIOBOOK", sent.variables.query.types.single())
        }
    }

    @Test
    fun `whitelist rejection at HTTP 200 raises unavailable`() {
        runBlocking {
            server.enqueue(
                MockResponse().setBody("""{"errors":[{"message":"Whitelist: query not found"}]}"""),
            )
            try {
                client.search("anything")
                fail("expected YandexUnavailableException")
            } catch (expected: YandexHttpClient.YandexUnavailableException) {
                assertTrue(expected.message.orEmpty().contains("Whitelist"))
            }
        }
    }

    @Test
    fun `malformed body raises unavailable`() {
        runBlocking {
            server.enqueue(MockResponse().setBody("<html>not json</html>"))
            try {
                client.search("anything")
                fail("expected YandexUnavailableException")
            } catch (expected: YandexHttpClient.YandexUnavailableException) {
                assertTrue(expected.message.orEmpty().contains("Malformed"))
            }
        }
    }
}
