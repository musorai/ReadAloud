// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librofm

import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * The transport contract (LIBROFM provider design 5, plan L1.3): the header
 * contract (AppVer/Device/OsVer pinned by L0), bearer attachment scoped to
 * allowed authorities AND /api/ paths, redirect stripping, and the failure
 * matrix (bot-gate 2xx-HTML / 401 session / 403 forbidden / retry only on
 * 429+5xx). The bearer arrives in L2 - the mechanism is tested here (the
 * Yandex R11 lesson).
 */
class LibroFmHttpClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: LibroFmHttpClient

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        client = LibroFmHttpClient(
            OkHttpClient(),
            setOf("${server.hostName}:${server.port}"),
        )
    }

    @After
    fun teardown() {
        try {
            server.shutdown()
        } catch (_: java.io.IOException) {
        }
    }

    @Test
    fun sendsTheHeaderContractOnEveryRequest() = runBlocking {
        server.enqueue(MockResponse().setBody("{}"))
        client.get("${server.url("/api/v10/explore/search?q=x&page=1")}")
        val recorded = server.takeRequest()
        assertEquals("7.38.2", recorded.getHeader("X-LibroFm-AppVer"))
        assertEquals("Pixel 8", recorded.getHeader("X-LibroFm-Device"))
        assertEquals("Android 34", recorded.getHeader("X-LibroFm-OsVer"))
        // The real OkHttp UA is sent automatically; the pinned contract is
        // the AppVer family only.
        assertTrue(recorded.getHeader("User-Agent")!!.startsWith("okhttp/"))
    }

    @Test
    fun bearerIsAttachedOnlyOnApiPathsOfAllowedAuthorities() = runBlocking {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("{}"))
        client.get("${server.url("/api/v10/library?page=1")}", bearerToken = "tok")
        assertEquals("Bearer tok", server.takeRequest().getHeader("Authorization"))
        // /oauth/token is credential-free: the password grant travels in the body.
        client.postJson("${server.url("/oauth/token")}", "{}")
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun crossHostRedirectStripsTheBearer() = runBlocking {
        // The first answer 302s to a foreign host; the followed request must
        // carry NO Authorization header.
        val foreign = MockWebServer()
        foreign.start()
        foreign.enqueue(MockResponse().setBody("{}"))
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", foreign.url("/api/v10/library?page=1")),
        )
        client.get("${server.url("/api/v10/library?page=1")}", bearerToken = "secret-token")
        val first = server.takeRequest()
        assertEquals("Bearer secret-token", first.getHeader("Authorization"))
        val followed = foreign.takeRequest()
        assertNull("the bearer must never cross hosts via a redirect", followed.getHeader("Authorization"))
        foreign.shutdown()
    }

    @Test
    fun htmlBodyOn2xxIsTheBotGateAndIsNeverParsed() = runBlocking {
        server.enqueue(
            MockResponse().setBody("<html><body>Access denied</body></html>")
                .setHeader("Content-Type", "text/html"),
        )
        try {
            client.get("${server.url("/api/v10/explore/search?q=x&page=1")}")
            fail("expected BotGateException")
        } catch (e: LibroFmHttpClient.BotGateException) {
            assertTrue(e.message!!.contains("never bypassed"))
        }
    }

    @Test
    fun http401IsTheSessionLadder() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"status_code":401}"""))
        try {
            client.get("${server.url("/api/v10/library?page=1")}", bearerToken = "tok")
            fail("expected LibroFmUnauthorizedException")
        } catch (_: LibroFmHttpClient.LibroFmUnauthorizedException) {
        }
    }

    @Test
    fun http403IsForbiddenAndNeverRetried() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403).setBody("<html>forbidden</html>"))
        try {
            client.get("${server.url("/api/v10/explore/search?q=x&page=1")}")
            fail("expected LibroFmForbiddenException")
        } catch (_: LibroFmHttpClient.LibroFmForbiddenException) {
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun retries429ThenSucceeds() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setBody("slow down"))
        server.enqueue(MockResponse().setBody("""{"audiobook_collection":{"audiobooks":[],"page":1,"total_pages":0}}"""))
        val body = client.get("${server.url("/api/v10/explore/search?q=x&page=1")}")
        assertTrue(body.contains("audiobook_collection"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun plain4xxFailsImmediatelyWithoutRetry() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("nope"))
        try {
            client.get("${server.url("/api/v10/explore/audiobook_details/000")}")
            fail("expected LibroFmUnavailableException")
        } catch (_: LibroFmHttpClient.LibroFmUnavailableException) {
        }
        assertEquals(1, server.requestCount)
    }
}
