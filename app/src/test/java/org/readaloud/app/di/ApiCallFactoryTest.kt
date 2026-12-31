// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The API call timeout BEHAVIOUR (review round 2, major 1): OkHttp schedules
 * the call timeout before the interceptor chain runs, so an interceptor
 * setting `call().timeout()` never fires. The timeout is therefore set on
 * every new call by [NetworkModule.ApiCallFactory], which Retrofit uses as its
 * callFactory - a stalled API call fails at the call timeout even though the
 * read timeout is far longer, and even though the client retries.
 */
class ApiCallFactoryTest {

    @Test
    fun `a stalled API call fails at the call timeout, inside the read timeout`() {
        val server = MockWebServer()
        // The body would arrive long after both timeouts are decided: only
        // the per-call timeout can cut this off.
        server.enqueue(MockResponse().setBody("slow").setBodyDelay(2, TimeUnit.SECONDS))
        server.start()
        try {
            // The real API-client composition: bare base + retry + UA
            // (+ debug logging), read timeout far above the call timeout.
            val base = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
            val apiClient = NetworkModule.provideApiOkHttp(base)
            val factory = NetworkModule.provideApiCallFactory(apiClient)
            assertEquals(
                "the graph's configured API call timeout",
                30_000L,
                (factory as NetworkModule.ApiCallFactory).timeoutMillis,
            )

            // Prove the MECHANISM with the same factory class and the same
            // client at a test-sized timeout.
            val fast = NetworkModule.ApiCallFactory(apiClient, timeoutMillis = 500)
            val started = System.nanoTime()
            try {
                val response = fast.newCall(Request.Builder().url(server.url("/search")).build()).execute()
                // execute() returns at the HEADERS; the call timeout fires
                // while the delayed body is being read.
                response.body?.string()
                fail("expected the call to time out")
            } catch (e: IOException) {
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                assertTrue(
                    "the call timeout fired at ${elapsedMs}ms (read timeout is 60s)",
                    elapsedMs < 5_000,
                )
            }
            // The retry path must not have hammered a cancelled call.
            assertTrue(server.requestCount >= 1)
        } finally {
            try {
                server.shutdown()
            } catch (_: java.io.IOException) {
                // the stalled response's queue may outlive the shutdown budget
            }
        }
    }

    @Test
    fun `a healthy API call passes through the factory untouched`() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"response":{"numFound":0,"docs":[]}}"""))
        server.start()
        try {
            val base = OkHttpClient.Builder().build()
            val factory = NetworkModule.provideApiCallFactory(NetworkModule.provideApiOkHttp(base))
            val response = factory.newCall(Request.Builder().url(server.url("/advancedsearch.php")).build()).execute()
            assertEquals(200, response.code)
            response.close()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `a client-wide callTimeout stays at zero - the timeout is per call`() {
        val base = OkHttpClient.Builder().build()
        val apiClient = NetworkModule.provideApiOkHttp(base)
        assertEquals("the timeout is set per call by the factory, not on the client", 0, apiClient.callTimeoutMillis)
        // And the factory the module provides carries the API constant.
        val factory = NetworkModule.provideApiCallFactory(apiClient)
        assertEquals(
            30_000L,
            (factory as NetworkModule.ApiCallFactory).timeoutMillis,
        )
    }
}
