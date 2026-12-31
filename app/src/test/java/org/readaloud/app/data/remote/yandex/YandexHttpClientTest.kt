// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.yandex

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Yandex provider design 5, plan Y1.3/Y1.10 (review finding R11):
 * - the credential header (`Auth-Token`, arriving in Y2) attaches ONLY to
 *   allow-listed API authorities;
 * - a cross-host redirect NEVER carries the credential header - the token
 *   cannot leak to `audio.bookmate.ru` or anywhere else through a 3xx
 *   (the investigation's redirect-host re-check rule);
 * - anonymous requests (no credential) carry no such header at all;
 * - challenge-shaped bodies raise the unavailable exception, never retried.
 */
class YandexHttpClientTest {

    private lateinit var apiServer: MockWebServer
    private lateinit var otherServer: MockWebServer
    private lateinit var client: YandexHttpClient

    @Before
    fun setup() {
        apiServer = MockWebServer()
        otherServer = MockWebServer()
        apiServer.start()
        otherServer.start()
        // Only the api server's authority is allow-listed: the other server
        // simulates any non-API host (audio host, unrelated host).
        client = YandexHttpClient(
            OkHttpClient(),
            setOf("${apiServer.hostName}:${apiServer.port}"),
        )
    }

    @After
    fun teardown() {
        apiServer.shutdown()
        otherServer.shutdown()
    }

    @Test
    fun `credential header attaches to an allowed host when set`() = runBlocking {
        apiServer.enqueue(MockResponse().setBody("""{"ok":true}"""))
        val body = client.get(apiServer.url("/x").toString(), credentialHeader = "y0_SECRET")
        assertEquals("""{"ok":true}""", body)
        val recorded = apiServer.takeRequest()
        assertEquals("y0_SECRET", recorded.getHeader("Auth-Token"))
    }

    @Test
    fun `anonymous requests carry no credential header`() = runBlocking {
        apiServer.enqueue(MockResponse().setBody("""{"ok":true}"""))
        client.get(apiServer.url("/x").toString())
        val recorded = apiServer.takeRequest()
        assertNull(recorded.getHeader("Auth-Token"))
    }

    @Test
    fun `cross-host redirect strips the credential header (R11)`() = runBlocking {
        // The API host answers 302 to the other server: the follow-up request
        // must arrive credential-free.
        otherServer.enqueue(MockResponse().setBody("""{"leaked":false}"""))
        apiServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(302)
                    .setHeader("Location", otherServer.url("/elsewhere").toString())
        }
        val body = client.get(apiServer.url("/start").toString(), credentialHeader = "y0_SECRET")
        assertEquals("""{"leaked":false}""", body)
        val redirected = otherServer.takeRequest()
        assertNull("credential leaked across a redirect", redirected.getHeader("Auth-Token"))
        assertEquals("/elsewhere", redirected.path)
    }

    @Test
    fun `same-host redirect keeps following with the credential intact`() = runBlocking {
        apiServer.enqueue(
            MockResponse().setResponseCode(302).setHeader("Location", "/final"),
        )
        apiServer.enqueue(MockResponse().setBody("""{"ok":true}"""))
        val body = client.get(apiServer.url("/start").toString(), credentialHeader = "y0_SECRET")
        assertEquals("""{"ok":true}""", body)
        apiServer.takeRequest() // the 302
        assertEquals("y0_SECRET", apiServer.takeRequest().getHeader("Auth-Token"))
    }

    @Test
    fun `challenge-shaped body raises unavailable without retry`() = runBlocking {
        val challenge = File("src/test/fixtures/yandex/cloudflare_challenge.html").readText()
        repeat(3) { apiServer.enqueue(MockResponse().setBody(challenge)) }
        try {
            client.get(apiServer.url("/x").toString())
            org.junit.Assert.fail("expected ChallengeException")
        } catch (expected: YandexHttpClient.ChallengeException) {
            assertTrue(expected.message.orEmpty().contains("Challenge"))
            // No retry into the challenge: exactly one request was made.
            assertEquals(1, apiServer.requestCount)
        }
    }
}
