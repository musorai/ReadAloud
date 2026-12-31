// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.youtube

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class YouTubeLinkInterceptorTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private class QueueGateway(private val urls: List<String>) : YouTubeExtractorGateway {
        val calls = AtomicInteger(0)
        override fun videoInfo(videoId: String): YouTubeVideoInfo {
            val idx = minOf(calls.getAndIncrement(), urls.size - 1)
            return YouTubeVideoInfo(
                id = videoId,
                title = "Title",
                uploaderName = "Uploader",
                description = null,
                durationSec = 3600,
                viewCount = 0,
                isVod = true,
                isShortForm = false,
                segments = emptyList(),
                audioStreams = listOf(
                    YouTubeAudioVariant(140, true, 128, true, urls[idx], 10_000),
                    YouTubeAudioVariant(139, true, 48, true, urls[idx] + "?itag139=1", 5_000),
                ),
            )
        }
        override fun search(query: String) = throw UnsupportedOperationException()
        override fun searchNext(query: String, continuationHandle: Any) = throw UnsupportedOperationException()
        override fun playlistPage(playlistUrl: String) = throw UnsupportedOperationException()
        override fun playlistNextPage(playlistUrl: String, continuationHandle: Any) = throw UnsupportedOperationException()
    }

    private fun mediaClient(gw: YouTubeExtractorGateway): OkHttpClient =
        YouTubeHttpClient.mediaClientFor(OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build(), YouTubeStreamResolver(gw))

    @Test
    fun rewritesLinkPreservesRangeAndStripsCredentials() {
        val targetUrl = server.url("/cdn/v1?expire=1797999999").toString()
        val gw = QueueGateway(listOf(targetUrl))
        val client = mediaClient(gw)
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/mp4").setBody("payload"))

        val link = "${server.url("/readaloud-link/u1LVuksdknk/140")}"
        client.newCall(
            Request.Builder().url(link)
                .header("Range", "bytes=12345-67890")
                .header("Cookie", "SESSION=secret")
                .header("Authorization", "Bearer secret")
                .build(),
        ).execute().use { r ->
            assertEquals(200, r.code)
            assertEquals("payload", r.body!!.string())
        }

        assertEquals(1, server.requestCount)
        val recorded = server.takeRequest()
        assertEquals("/cdn/v1", recorded.requestUrl!!.encodedPath)
        assertEquals("bytes=12345-67890", recorded.getHeader("Range"))
        assertNull(recorded.getHeader("Cookie"))
        assertNull(recorded.getHeader("Authorization"))
    }

    @Test
    fun media403InvalidatesAndRetriesOnceWithFreshUrl() {
        val u1 = server.url("/cdn/first").toString()
        val u2 = server.url("/cdn/second").toString()
        val gw = QueueGateway(listOf(u1, u2))
        val client = mediaClient(gw)
        server.enqueue(MockResponse().setResponseCode(403).setBody("forbidden"))
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-3/100").setBody("abcd"))

        val link = server.url("/readaloud-link/u1LVuksdknk/140")
        client.newCall(Request.Builder().url(link).header("Range", "bytes=0-3").build()).execute().use { r ->
            assertEquals(206, r.code)
            assertEquals("abcd", r.body!!.string())
        }
        assertEquals(2, gw.calls.get())
        assertEquals(2, server.requestCount)
        assertEquals("/cdn/first", server.takeRequest().requestUrl!!.encodedPath)
        assertEquals("/cdn/second", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test
    fun second403DoesNotLoopAndInvalidatesForNextOpen() {
        val u1 = server.url("/cdn/1").toString()
        val u2 = server.url("/cdn/2").toString()
        val u3 = server.url("/cdn/3").toString()
        val gw = QueueGateway(listOf(u1, u2, u3))
        val client = mediaClient(gw)
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(200).setBody("fresh-ok"))

        val link = server.url("/readaloud-link/u1LVuksdknk/140")
        client.newCall(Request.Builder().url(link).build()).execute().use { r ->
            assertEquals(403, r.code)
        }
        assertEquals(2, server.requestCount)
        assertEquals(2, gw.calls.get())

        // A later open on the SAME client/resolver (e.g. player queue rebuild) must NOT reuse the failed u2:
        client.newCall(Request.Builder().url(link).build()).execute().use { r ->
            assertEquals(200, r.code)
            assertEquals("fresh-ok", r.body!!.string())
        }
        assertEquals(3, gw.calls.get())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun nonLinkRequestsPassThroughUntouched() {
        val gw = QueueGateway(listOf(server.url("/unused").toString()))
        val client = mediaClient(gw)
        server.enqueue(MockResponse().setResponseCode(200).setBody("direct"))
        client.newCall(Request.Builder().url(server.url("/normal")).build()).execute().use { r ->
            assertEquals("direct", r.body!!.string())
        }
        assertEquals(0, gw.calls.get())
    }

    @Test
    fun resumeRangeOnAutoItagRefusesItagSwitchAfterRefresh() {
        val u140 = server.url("/cdn/140").toString()
        val u139 = server.url("/cdn/139").toString()
        // First resolve (fresh start, no Range) picks 140. Then invalidate + refresh returns a table without 140.
        val switchingGw = object : YouTubeExtractorGateway {
            val calls = AtomicInteger(0)
            override fun videoInfo(videoId: String): YouTubeVideoInfo {
                val n = calls.incrementAndGet()
                val streams = if (n == 1) {
                    listOf(
                        YouTubeAudioVariant(140, true, 128, true, u140, 1000),
                        YouTubeAudioVariant(139, true, 48, true, u139, 500),
                    )
                } else {
                    listOf(YouTubeAudioVariant(139, true, 48, true, u139, 500))
                }
                return YouTubeVideoInfo(videoId, "t", "u", null, 100, 1, true, false, emptyList(), streams)
            }
            override fun search(query: String) = throw UnsupportedOperationException()
            override fun searchNext(query: String, continuationHandle: Any) = throw UnsupportedOperationException()
            override fun playlistPage(playlistUrl: String) = throw UnsupportedOperationException()
            override fun playlistNextPage(playlistUrl: String, continuationHandle: Any) = throw UnsupportedOperationException()
        }
        val client = mediaClient(switchingGw)
        server.enqueue(MockResponse().setResponseCode(403)) // forces refresh on first request with Range
        val link = server.url("/readaloud-link/u1LVuksdknk/0")
        assertThrows(YouTubeStreamUnavailableException::class.java) {
            client.newCall(Request.Builder().url(link).header("Range", "bytes=100-").build()).execute()
        }
        assertEquals(2, switchingGw.calls.get())
        assertEquals("only one network request to cdn/140 happened before refresh refusal", 1, server.requestCount)
    }
}
