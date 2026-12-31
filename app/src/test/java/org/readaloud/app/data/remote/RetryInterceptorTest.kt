// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * RetryInterceptor rules (review remediation M1/M2/F6.6, T1): a cancelled call
 * never retries, only GET/HEAD retry, 429 honours a bounded Retry-After and
 * raises the typed [RateLimitException], and a retryable response body is
 * closed before the next attempt.
 *
 * Runs against a hand-rolled chain (no sockets): the chain counts [proceed]
 * calls and hands out responses whose bodies flag when they are closed.
 */
class RetryInterceptorTest {

    /** Records proceed() calls; each queued answer is returned in order. */
    private class FakeChain(
        private val call: FakeCall,
        private val request: Request,
        private val responses: MutableList<Answer>,
        /** The loop's Nth proceed() cancels the call (a scope torn down mid-flight). */
        private val cancelAfterProceed: Int? = null,
    ) : Interceptor.Chain {
        val proceeded = mutableListOf<Request>()
        val closedBodies = mutableListOf<ClosedBody>()

        sealed interface Answer {
            data class Respond(val code: Int, val retryAfter: String? = null) : Answer
            data class Fail(val error: IOException) : Answer
        }

        inner class ClosedBody : ResponseBody() {
            var closed = false
            private val source = okio.Buffer().writeUtf8("body")

            override fun contentType() = "text/plain".toMediaType()
            override fun contentLength() = 4L
            override fun source() = source
            override fun close() {
                closed = true
                closedBodies.add(this)
                super.close()
            }
        }

        override fun request(): Request = request
        override fun call(): Call = call
        override fun connection(): okhttp3.Connection? = null
        override fun connectTimeoutMillis(): Int = 10_000
        override fun withConnectTimeout(timeoutMillis: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun readTimeoutMillis(): Int = 10_000
        override fun withReadTimeout(timeoutMillis: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun writeTimeoutMillis(): Int = 10_000
        override fun withWriteTimeout(timeoutMillis: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun proceed(request: Request): Response {
            proceeded.add(request)
            if (proceeded.size == cancelAfterProceed) call.cancel()
            if (responses.isEmpty()) fail("chain queried more attempts than scripted")
            return when (val answer = responses.removeAt(0)) {
                is Answer.Fail -> throw answer.error
                is Answer.Respond -> {
                    val body = ClosedBody()
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(answer.code)
                        .message("answer")
                        .body(body)
                        .apply { answer.retryAfter?.let { header("Retry-After", it) } }
                        .build()
                }
            }
        }
    }

    /** Minimal Call whose cancellation flag the test controls. */
    private class FakeCall(private val request: Request) : Call {
        @Volatile
        var canceled = false
        override fun request(): Request = request
        override fun execute(): Response = throw UnsupportedOperationException()
        override fun enqueue(responseCallback: Callback) = throw UnsupportedOperationException()
        override fun cancel() {
            canceled = true
        }
        override fun isExecuted(): Boolean = false
        override fun isCanceled(): Boolean = canceled
        override fun timeout(): Timeout = Timeout()
        override fun clone(): Call = throw UnsupportedOperationException()
    }

    private fun get() = Request.Builder().url("https://example.org/search").get().build()

    @Test
    fun `retries a 5xx GET and returns the later response`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(
                FakeChain.Answer.Respond(503),
                FakeChain.Answer.Respond(200),
            ),
        )
        val interceptor = RetryInterceptor(maxAttempts = 3, baseDelayMillis = 1)
        val response = interceptor.intercept(chain)
        assertEquals(200, response.code)
        assertEquals(2, chain.proceeded.size)
        // The retryable 5xx body was closed so the connection returns to the pool.
        assertEquals(1, chain.closedBodies.size)
        assertTrue(chain.closedBodies[0].closed)
    }

    @Test
    fun `a cancelled call stops retrying immediately`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(FakeChain.Answer.Respond(503), FakeChain.Answer.Respond(200)),
            cancelAfterProceed = 1, // the scope is torn down during attempt 1
        )
        val interceptor = RetryInterceptor(maxAttempts = 3, baseDelayMillis = 1)
        try {
            interceptor.intercept(chain)
            fail("expected the failure to surface")
        } catch (_: IOException) {
            // the scripted 503 (as an IOException) is reported, no second attempt
        }
        assertEquals(1, chain.proceeded.size)
    }

    @Test
    fun `a cancellation between attempts stops the loop`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(
                FakeChain.Answer.Fail(IOException("dropped")),
                FakeChain.Answer.Respond(200),
            ),
            cancelAfterProceed = 1, // cancel fires between attempt 1 and 2
        )
        val interceptor = RetryInterceptor(maxAttempts = 3, baseDelayMillis = 1)
        try {
            interceptor.intercept(chain)
            fail("expected the failure to surface without a second attempt")
        } catch (e: IOException) {
            assertEquals("dropped", e.message)
        }
        assertEquals(1, chain.proceeded.size)
    }

    @Test
    fun `a POST is never retried`() {
        val request = Request.Builder()
            .url("https://example.org/ajax")
            .post(RequestBody.create("text/plain".toMediaType(), "x"))
            .build()
        val call = FakeCall(request)
        val chain = FakeChain(
            call, request,
            mutableListOf(FakeChain.Answer.Respond(503), FakeChain.Answer.Respond(200)),
        )
        val interceptor = RetryInterceptor(maxAttempts = 3, baseDelayMillis = 1)
        val response = interceptor.intercept(chain)
        assertEquals(503, response.code)
        assertEquals(1, chain.proceeded.size)
    }

    @Test
    fun `429 with a bounded Retry-After waits and retries`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(
                FakeChain.Answer.Respond(429, retryAfter = "1"),
                FakeChain.Answer.Respond(200),
            ),
        )
        val started = System.nanoTime()
        val interceptor = RetryInterceptor(maxAttempts = 3, baseDelayMillis = 1)
        val response = interceptor.intercept(chain)
        assertEquals(200, response.code)
        val waitedMillis = (System.nanoTime() - started) / 1_000_000
        assertTrue("Retry-After wait of ${waitedMillis}ms", waitedMillis >= 900)
        assertEquals(1, chain.closedBodies.size) // the 429 body was closed
    }

    @Test
    fun `429 with a Retry-After beyond the bound fails fast with the typed error`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(FakeChain.Answer.Respond(429, retryAfter = "9999")),
        )
        val interceptor = RetryInterceptor(maxAttempts = 3, baseDelayMillis = 1)
        try {
            interceptor.intercept(chain)
            fail("expected RateLimitException")
        } catch (e: RateLimitException) {
            assertEquals(9999L, e.retryAfterSeconds)
        }
        assertEquals(1, chain.proceeded.size) // no pointless retry
    }

    @Test
    fun `429 on the last attempt raises the typed error`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(
                FakeChain.Answer.Respond(429, retryAfter = "1"),
                FakeChain.Answer.Respond(429, retryAfter = "1"),
            ),
        )
        val interceptor = RetryInterceptor(maxAttempts = 2, baseDelayMillis = 1)
        try {
            interceptor.intercept(chain)
            fail("expected RateLimitException")
        } catch (_: RateLimitException) {
        }
        assertEquals(2, chain.proceeded.size)
    }

    @Test
    fun `an IOException is retried and rethrown when attempts run out`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(
                FakeChain.Answer.Fail(IOException("dropped")),
                FakeChain.Answer.Fail(IOException("dropped again")),
            ),
        )
        val interceptor = RetryInterceptor(maxAttempts = 2, baseDelayMillis = 1)
        try {
            interceptor.intercept(chain)
            fail("expected the IOException to surface")
        } catch (e: IOException) {
            assertEquals("dropped again", e.message)
        }
        assertEquals(2, chain.proceeded.size)
    }

    @Test
    fun `a plain 404 passes through untouched`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(FakeChain.Answer.Respond(404)),
        )
        val interceptor = RetryInterceptor(maxAttempts = 3, baseDelayMillis = 1)
        val response = interceptor.intercept(chain)
        assertEquals(404, response.code)
        assertEquals(1, chain.proceeded.size)
    }

    // --- review round 2, items 6 and 7 ---

    @Test
    fun `an IOException on a POST is final`() {
        val request = Request.Builder()
            .url("https://example.org/ajax")
            .post(RequestBody.create("text/plain".toMediaType(), "x"))
            .build()
        val call = FakeCall(request)
        val chain = FakeChain(
            call, request,
            mutableListOf(
                FakeChain.Answer.Fail(IOException("dropped")),
                FakeChain.Answer.Respond(200),
            ),
        )
        val interceptor = RetryInterceptor(maxAttempts = 3, baseDelayMillis = 1)
        try {
            interceptor.intercept(chain)
            fail("expected the POST failure to surface without a retry")
        } catch (e: IOException) {
            assertEquals("dropped", e.message)
        }
        assertEquals("no second attempt for a POST", 1, chain.proceeded.size)
    }

    @Test
    fun `a Retry-After wait replaces the next backoff, never stacks`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(
                FakeChain.Answer.Respond(429, retryAfter = "2"),
                FakeChain.Answer.Respond(200),
            ),
        )
        val waits = mutableListOf<Long>()
        val interceptor = RetryInterceptor(
            maxAttempts = 3, baseDelayMillis = 1000, sleeper = { waits.add(it) },
        )
        interceptor.intercept(chain)
        assertEquals("one wait only: the Retry-After", listOf(2000L), waits)
        assertEquals(2, chain.proceeded.size)
    }

    @Test
    fun `a missing Retry-After waits the base delay and it is not doubled`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(
                FakeChain.Answer.Respond(429),
                FakeChain.Answer.Respond(200),
            ),
        )
        val waits = mutableListOf<Long>()
        val interceptor = RetryInterceptor(
            maxAttempts = 3, baseDelayMillis = 1000, sleeper = { waits.add(it) },
        )
        interceptor.intercept(chain)
        assertEquals("the 429 fall-back wait only", listOf(1000L), waits)
    }

    @Test
    fun `a 5xx failure still waits exponential backoff`() {
        val call = FakeCall(get())
        val chain = FakeChain(
            call, get(),
            mutableListOf(
                FakeChain.Answer.Respond(503),
                FakeChain.Answer.Respond(200),
            ),
        )
        val waits = mutableListOf<Long>()
        val interceptor = RetryInterceptor(
            maxAttempts = 3, baseDelayMillis = 1000, sleeper = { waits.add(it) },
        )
        interceptor.intercept(chain)
        assertEquals(listOf(1000L), waits)
    }
}
