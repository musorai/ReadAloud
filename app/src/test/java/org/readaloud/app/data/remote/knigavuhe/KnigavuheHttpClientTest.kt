// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.knigavuhe

import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.system.measureTimeMillis

/**
 * Knigavuhe HTTP client contract (provider design 5, review finding 2):
 * bounded retries with backoff, challenge detection without bypass, and the
 * concurrency-capped batch fetch that replaces akniga's serial 2s-gap
 * throttle for validation-heavy paths.
 */
class KnigavuheHttpClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: KnigavuheHttpClient
    private lateinit var base: String

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        base = server.url("/").toString().trimEnd('/')
        client = KnigavuheHttpClient(base, OkHttpClient())
    }

    @After
    fun teardown() {
        try {
            server.shutdown()
        } catch (_: java.io.IOException) {
            // a deliberately stalled response's queue can outlive the
            // shutdown budget; the client side has already moved on
        }
    }

    @Test
    fun batchFetchCancelsTheRestOnTheFirstChallenge() = runBlocking {
        // Review round 2, item 14: a challenge answer cancels the WHOLE batch
        // (the edge is blocking us - more requests invite a block), and the
        // typed exception surfaces instead of a partial result map.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when {
                    request.path.orEmpty().contains("challenge") -> MockResponse()
                        .setBody(
                            "<html><head><meta id=\"__ddg1__\"></head>" +
                                "<body>checking your browser before accessing</body></html>",
                        )
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                    // The other candidates stall well past the challenge:
                    // if the batch waited them out the 3s limit would fail.
                    else -> MockResponse().setBodyDelay(8, java.util.concurrent.TimeUnit.SECONDS)
                        .setBody("<html><body>slow</body></html>")
                }
            }
        }
        val urls = listOf(
            "$base/book/slow-one/", "$base/book/challenge-one/", "$base/book/slow-two/",
        )
        val elapsed = measureTimeMillis {
            try {
                client.fetchHtmlBatch(urls)
                throw AssertionError("expected KnigavuheChallengeException")
            } catch (expected: KnigavuheHttpClient.KnigavuheChallengeException) {
                // the challenge surfaced while the slow fetches were cancelled
            }
        }
        assertTrue(
            "the batch ended at the challenge (${elapsed}ms), not after the stalled fetches",
            elapsed < 3_000,
        )
    }

    @Test
    fun aChallengeInOneBatchDoesNotCancelACallOutsideIt() = runBlocking {
        // Review round 3, M2: the client's call tracking is PER BATCH. A
        // challenge in batch A must not cancel a concurrent call made
        // outside any batch (another screen's details fetch survives).
        val outsideDone = kotlinx.coroutines.CompletableDeferred<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when {
                    request.path.orEmpty().contains("challenge") -> MockResponse()
                        .setBody(
                            "<html><head><meta id=\"__ddg1__\"></head>" +
                                "<body>checking your browser before accessing</body></html>",
                        )
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                    request.path.orEmpty().contains("outside") -> {
                        // Served while the batch is challenge-blocked; the
                        // outside call must still complete with its body.
                        MockResponse().setBody("<html><body>outside ok</body></html>")
                            .setHeader("Content-Type", "text/html; charset=utf-8")
                            .setBodyDelay(1, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    // The batch's own calls stall well past every limit.
                    else -> MockResponse().setBodyDelay(8, java.util.concurrent.TimeUnit.SECONDS)
                        .setBody("<html><body>batch-slow</body></html>")
                }
            }
        }
        val outside = launch {
            outsideDone.complete(client.fetchHtml("$base/book/outside/"))
        }
        // Let the outside call reach the server (its body lands ~1s in).
        delay(300)
        val batchElapsed = measureTimeMillis {
            try {
                client.fetchHtmlBatch(listOf("$base/book/challenge-one/", "$base/book/batch-slow/"))
                throw AssertionError("expected KnigavuheChallengeException")
            } catch (expected: KnigavuheHttpClient.KnigavuheChallengeException) {
            }
        }
        // Review round 4, item 2: with the batch's calls actually registered,
        // the challenge ends THIS batch at once (an 8s stall would blow it).
        assertTrue("batch ended at ${batchElapsed}ms", batchElapsed < 3_000)
        // The outside call survived the batch's challenge.
        withTimeout(5_000) { assertTrue(outsideDone.await().contains("outside ok")) }
        outside.cancel()
    }

    @Test
    fun batchFetchRunsInParallelNotSerially() = runBlocking {
        // Finding 2: twenty serial fetches at the per-request latency would
        // blow the source budget; the capped batch must overlap them. Each
        // response is delayed 250ms: 10 URLs at concurrency 5 finish in ~2
        // waves (~0.6s), while a serial gap design would need >= 2.5s.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                Thread.sleep(250)
                return MockResponse()
                    .setBody("<html><body>ok</body></html>")
                    .setHeader("Content-Type", "text/html")
            }
        }
        val urls = (1..10).map { "$base/book/$it/" }
        var took = 0L
        val map = run {
            took = measureTimeMillis {
                val fetched = client.fetchHtmlBatch(urls)
                assertEquals(10, fetched.size)
                assertTrue("all fetched", fetched.values.all { it != null })
            }
        }
        // Serial would be >= 2.5s; parallel-5 lands near 0.6s. A generous
        // upper bound keeps the test meaningful without flaking.
        assertTrue("batch overlapped requests (took ${took}ms)", took < 1800)
    }

    @Test
    fun retriesThenSucceedsOnTransientFailure() = runBlocking {
        // 500, 500, then the fixture: bounded retries with backoff recover.
        val fixture = File("src/test/fixtures/knigavuhe/book_most_trolley.html").readText()
        var served = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                served++
                return if (served <= 2) {
                    MockResponse().setResponseCode(500)
                } else {
                    MockResponse()
                        .setBody(fixture)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                }
            }
        }
        val html = client.fetchHtml("$base/book/most-trollejj/")
        assertTrue(html.contains("BookPlayer"))
        assertEquals(3, served)
    }

    @Test
    fun challengePageIsReportedNotBypassed() = runBlocking {
        // DDoS-Guard interstitial: reported as a TYPED challenge, never
        // bypassed, and never retried - review remediation F5.6: exactly one
        // request leaves the device.
        var served = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                served++
                return MockResponse()
                    .setBody("<html><body>__ddg1234 checking your browser ... challenge</body></html>")
                    .setHeader("Content-Type", "text/html")
            }
        }
        val outcome = runCatching { client.fetchHtml("$base/book/x/") }
        assertTrue(outcome.isFailure)
        assertTrue(
            "typed challenge expected: ${outcome.exceptionOrNull()}",
            outcome.exceptionOrNull() is KnigavuheHttpClient.KnigavuheChallengeException,
        )
        assertEquals("a challenge is answered once, never retried", 1, served)
    }

    @Test
    fun protectionStatusIsReportedNotRetried() = runBlocking {
        // 403: a protection answer, not a transient failure - a typed
        // exception on the FIRST attempt (no retry loop against the edge).
        var served = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                served++
                return MockResponse().setResponseCode(403)
            }
        }
        val outcome = runCatching { client.fetchHtml("$base/book/x/") }
        assertTrue(outcome.isFailure)
        assertTrue(
            "typed protection expected: ${outcome.exceptionOrNull()}",
            outcome.exceptionOrNull() is KnigavuheHttpClient.KnigavuheProtectionException,
        )
        assertEquals("a protection answer is never retried", 1, served)
    }
}