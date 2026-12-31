// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.akniga

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Regression test for the v0.0.1/v0.0.2 self-deadlock: getBookData acquired the
 * client mutex and then called getToken/ensureSecurityKey, which acquire the same
 * non-reentrant kotlinx Mutex - the call suspended forever and the book detail
 * screen spun indefinitely.
 *
 * Runs the full getBookData flow against MockWebServer using recorded fixture
 * responses. The withTimeout makes the deadlock failure mode an explicit test
 * failure instead of a hang. Also verifies item parsing and res decryption
 * against the recorded live data.
 */
class AknigaHttpClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: AknigaHttpClient

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        client = AknigaHttpClient(AknigaCrypto(), Json { ignoreUnknownKeys = true }, base, OkHttpClient())
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    // --- Review round 2, items 7, 12, 13 ---

    @Test
    fun `fetchHtml fails at the per-call timeout on a stalled answer`() = runBlocking {
        // Item 7: fetchHtml goes through the newCall() helper, so the PER-CALL
        // timeout applies (before the fix a stalled page hung until the 30s
        // read timeout). A 300ms call timeout against a response that never
        // comes must fail fast - proving the helper's timeout is set.
        server.shutdown()
        server = MockWebServer()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        val fastClient = AknigaHttpClient(
            AknigaCrypto(), Json { ignoreUnknownKeys = true }, base,
            OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build(),
            callTimeoutMs = 300,
        )
        val started = System.nanoTime()
        try {
            withTimeout(10_000) {
                fastClient.fetchHtml(server.url("/page").toString())
            }
            throw AssertionError("expected the call timeout to fire")
        } catch (e: org.readaloud.app.data.remote.akniga.AknigaHttpClient.AknigaHttpException) {
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("failed at the call timeout (${elapsedMs}ms)", elapsedMs < 5_000)
        } catch (e: java.io.IOException) {
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("failed at the call timeout (${elapsedMs}ms)", elapsedMs < 5_000)
        }
    }

    @Test
    fun `a 403 that is a challenge page is typed as a challenge, not an http failure`() = runBlocking {
        // Item 12: the body is read BEFORE classifying non-2xx answers.
        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """<html><body id="__ddg2"></body><script>__ddg_="checking your browser";</script></html>""",
            ).setHeader("Content-Type", "text/html"),
        )
        try {
            client.fetchHtml(server.url("/page").toString())
            throw AssertionError("expected AknigaChallengeException")
        } catch (expected: AknigaHttpClient.AknigaChallengeException) {
        }
    }

    @Test
    fun `a challenge in the token flow is final, never retried`() = runBlocking {
        // Item 12: the key page answers, but the token POST gets a challenge -
        // final on the FIRST attempt (the old loop ran it twice).
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                "<html><script>var LIVESTREET_SECURITY_KEY = 'fef6c10df2ec1c3527051208f2be5f1a';</script></html>",
            ).setHeader("Content-Type", "text/html"),
        )
        server.enqueue(MockResponse().setResponseCode(403).setBody("__ddg_ challenge"))
        try {
            client.getToken("123", server.url("/book").toString())
            throw AssertionError("expected AknigaChallengeException")
        } catch (expected: AknigaHttpClient.AknigaChallengeException) {
        }
        assertEquals(
            "one key fetch + ONE token post (no retry)",
            2,
            server.requestCount,
        )
    }

    @Test
    fun `getBookData completes without deadlocking and decrypts the audio url`() = runBlocking {
        // 1. book page containing the security key (fetched by ensureSecurityKeyLocked)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("<html><script>var LIVESTREET_SECURITY_KEY = 'fef6c10df2ec1c3527051208f2be5f1a';</script></html>")
                .setHeader("Content-Type", "text/html")
        )
        // 2. token response
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"token":"dGVzdHRva2Vu","sMsgTitle":"","sMsg":"","bStateError":false}""")
                .setHeader("Content-Type", "application/json")
        )
        // 3. book data with the recorded res blob (decrypts with candidate passphrase #1)
        val bookDataJson = File("src/test/fixtures/akniga/bookdata_nohls.json").readText()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(bookDataJson)
                .setHeader("Content-Type", "application/json")
        )

        val base = server.url("/").toString().trimEnd('/')
        val referer = "$base/vecherov-sergey-ezhik-pushok"

        // Before the mutex fix this hung forever; the timeout turns that into a failure
        val data = withTimeout(30_000) {
            client.getBookData("103663", referer)
        }

        // Items parsed from the recorded fixture
        assertEquals("Вечеров Сергей – Ежик Пушок", data.title)
        assertEquals(1, data.items.size)
        assertEquals("Ежик Пушок", data.items[0].title)
        assertEquals(355L, data.items[0].duration)
        assertEquals(0L, data.items[0].timeFromStart)

        // res blob decrypted to the recorded CDN URL
        assertNotNull("audioUrl should decrypt from the fixture res blob", data.audioUrl)
        assertTrue(
            "unexpected audioUrl: ${data.audioUrl}",
            data.audioUrl!!.startsWith("https://r1.akniga.club/s/b/103663/"),
        )

        // All three requests hit the expected endpoints in order
        val paths = (0 until 3).map { server.takeRequest(5, TimeUnit.SECONDS)?.path.orEmpty() }
        assertTrue(paths[0].endsWith("vecherov-sergey-ezhik-pushok"))
        assertEquals("/ajax/player/token", paths[1])
        assertEquals("/ajax/b/103663", paths[2])
    }

    // --- F5.3: defensive token parsing, session recovery, typed failures ---

    private fun keyPage() = MockResponse()
        .setResponseCode(200)
        .setBody("<html><script>var LIVESTREET_SECURITY_KEY = 'fef6c10df2ec1c3527051208f2be5f1a';</script></html>")
        .setHeader("Content-Type", "text/html")

    @Test
    fun `hacking token body resets the key and retries once inside the lock`() = runBlocking {
        // Attempt 1: key page, token answer "Hacking attemp!" -> the session
        // resets and ONE retry runs; attempt 2 answers the same -> the typed
        // exception surfaces with the body excerpt.
        server.enqueue(keyPage())
        server.enqueue(MockResponse().setBody("Hacking attemp! Try again later"))
        server.enqueue(keyPage())
        server.enqueue(MockResponse().setBody("Hacking attemp! Try again later"))
        val outcome = runCatching {
            withTimeout(30_000) { client.getToken("103663", server.url("/").toString()) }
        }
        assertTrue(outcome.isFailure)
        assertTrue(
            "typed exception expected, got ${outcome.exceptionOrNull()}",
            outcome.exceptionOrNull() is AknigaHttpClient.AknigaException,
        )
        // key, token, key, token: exactly one recovery retry, inside the lock.
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `non-json token body becomes an exception after one retry`() = runBlocking {
        // An HTML challenge page in place of the JSON token answer: the
        // defensive parse refuses it, the key resets, the retry hits HTML
        // again and the typed exception surfaces.
        server.enqueue(keyPage())
        server.enqueue(MockResponse().setBody("<html><body>nginx error page</body></html>"))
        server.enqueue(keyPage())
        server.enqueue(MockResponse().setBody("<html><body>nginx error page</body></html>"))
        val outcome = runCatching {
            withTimeout(30_000) { client.getToken("103663", server.url("/").toString()) }
        }
        assertTrue(outcome.isFailure)
        assertTrue(outcome.exceptionOrNull() is AknigaHttpClient.AknigaException)
    }

    @Test
    fun `recovered session succeeds on the retry`() = runBlocking {
        // The recovery path actually recovers: attempt 1 fails with a Hacking
        // answer, attempt 2 (fresh key) succeeds.
        server.enqueue(keyPage())
        server.enqueue(MockResponse().setBody("Hacking attemp!"))
        server.enqueue(keyPage())
        server.enqueue(
            MockResponse().setBody("""{"token":"dGVzdHRva2Vu","sMsg":"","bStateError":false}"""),
        )
        val token = withTimeout(30_000) { client.getToken("103663", server.url("/").toString()) }
        assertEquals("dGVzdHRva2Vu", token)
    }

    @Test
    fun `bStateError surfaces sMsg and never retries`() = runBlocking {
        // A JSON error answer is a server-side refusal: sMsg is surfaced and
        // no second attempt runs (only key + token were requested).
        server.enqueue(keyPage())
        server.enqueue(
            MockResponse().setBody("""{"token":"","sMsg":"Ошибка доступа","bStateError":true}"""),
        )
        val outcome = runCatching {
            withTimeout(30_000) { client.getToken("103663", server.url("/").toString()) }
        }
        assertTrue(outcome.isFailure)
        assertTrue(outcome.exceptionOrNull()!!.message!!.contains("Ошибка доступа"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `403 on the token endpoint is a typed failure`() = runBlocking {
        // HTTP-level failures are FINAL (no recovery retry): the repository
        // invalidates the session instead. Exactly two requests leave.
        server.enqueue(keyPage())
        server.enqueue(MockResponse().setResponseCode(403))
        val outcome = runCatching {
            withTimeout(30_000) { client.getToken("103663", server.url("/").toString()) }
        }
        assertTrue(outcome.isFailure)
        assertTrue(
            "typed HTTP failure expected, got ${outcome.exceptionOrNull()}",
            outcome.exceptionOrNull() is AknigaHttpClient.AknigaHttpException,
        )
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `ddos-guard challenge page is a typed failure`() = runBlocking {
        // akniga sits behind DDoS-Guard too: a challenge body is reported as
        // a typed challenge, never bypassed.
        server.enqueue(
            MockResponse()
                .setBody("<html><body>__ddg1 checking your browser before accessing</body></html>")
                .setHeader("Content-Type", "text/html"),
        )
        val outcome = runCatching { client.fetchHtml(server.url("/").toString()) }
        assertTrue(outcome.isFailure)
        assertTrue(
            "typed challenge expected, got ${outcome.exceptionOrNull()}",
            outcome.exceptionOrNull() is AknigaHttpClient.AknigaChallengeException,
        )
    }

    @Test
    fun `getBookData surfaces sMsg when bStateError is set`() = runBlocking {
        // The book-data endpoint answers a JSON refusal: sMsg lands in the
        // exception message.
        server.enqueue(keyPage())
        server.enqueue(MockResponse().setBody("""{"token":"t","sMsg":"","bStateError":false}"""))
        server.enqueue(
            MockResponse().setBody("""{"res":null,"sMsg":"Подписка не активна","bStateError":true}"""),
        )
        val outcome = runCatching {
            withTimeout(30_000) { client.getBookData("103663", server.url("/").toString()) }
        }
        assertTrue(outcome.isFailure)
        assertTrue(outcome.exceptionOrNull()!!.message!!.contains("Подписка не активна"))
    }
}