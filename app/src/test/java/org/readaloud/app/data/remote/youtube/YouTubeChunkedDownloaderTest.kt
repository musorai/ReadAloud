// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.youtube

import java.io.File
import java.nio.file.Files
import kotlin.math.min
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlinx.coroutines.runBlocking

class YouTubeChunkedDownloaderTest {
    private lateinit var server: MockWebServer
    private lateinit var dir: File
    private val bytes = ByteArray(10_250) { (it % 197).toByte() }

    private inner class SingleStreamGateway(private vararg val urls: String) : YouTubeExtractorGateway {
        var calls = 0
        override fun videoInfo(videoId: String): YouTubeVideoInfo {
            val idx = minOf(calls, urls.size - 1)
            calls++
            return YouTubeVideoInfo(
                videoId, "t", "u", null, 60, 1, true, false, emptyList(),
                listOf(YouTubeAudioVariant(140, true, 128, true, urls[idx], bytes.size.toLong())),
            )
        }
        override fun search(query: String) = throw UnsupportedOperationException()
        override fun searchNext(query: String, continuationHandle: Any) = throw UnsupportedOperationException()
        override fun playlistPage(playlistUrl: String) = throw UnsupportedOperationException()
        override fun playlistNextPage(playlistUrl: String, continuationHandle: Any) = throw UnsupportedOperationException()
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        dir = Files.createTempDirectory("yt-chunks-test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        dir.deleteRecursively()
    }

    private fun rangeDispatcher(
        truncateFirstOnce: MutableSet<String>? = null,
        fail403OnceRanges: MutableSet<String>? = null,
        overrideTotal: Long? = null,
    ): Pair<Dispatcher, MutableList<String>> {
        val seenRanges = mutableListOf<String>()
        val d = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range") ?: return MockResponse().setResponseCode(400)
                seenRanges.add(range)
                if (fail403OnceRanges != null && fail403OnceRanges.remove(range)) {
                    return MockResponse().setResponseCode(403)
                }
                val parts = range.removePrefix("bytes=").split("-")
                val start = parts[0].toInt()
                val end = minOf(parts[1].toInt(), bytes.size - 1)
                if (truncateFirstOnce != null && truncateFirstOnce.remove(range)) {
                    // Truncated body (half the requested bytes) -> downloader must retry this chunk.
                    val partial = bytes.copyOfRange(start, start + (end - start) / 2)
                    return MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes $start-$end/${overrideTotal ?: bytes.size}")
                        .setBody(Buffer().write(partial))
                }
                val slice = bytes.copyOfRange(start, end + 1)
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Type", "audio/mp4")
                    .setHeader("Content-Range", "bytes $start-$end/${overrideTotal ?: bytes.size}")
                    .setHeader("Content-Length", slice.size.toString())
                    .setBody(Buffer().write(slice))
            }
        }
        return Pair(d, seenRanges)
    }

    private fun downloader(gw: SingleStreamGateway, chunkSize: Long = 1024L) =
        YouTubeChunkedDownloader(YouTubeStreamResolver(gw), OkHttpClient.Builder().build(), chunkSizeBytes = chunkSize)

    @Test
    fun multiChunkDownloadUsesOnlyBoundedRangesAndProducesExactBytes() = runBlocking {
        val (d, ranges) = rangeDispatcher()
        server.dispatcher = d
        val url = server.url("/cdn1").toString()
        val link = YouTubeLinks.linkUrl("u1LVuksdknk", 140, bytes.size.toLong())
        val part = File(dir, "a.part")

        val out = downloader(SingleStreamGateway(url)).downloadToPart(link, part)
        assertEquals(YouTubeChunkedDownloader.Status.COMPLETE, out.status)
        assertTrue(part.readBytes().contentEquals(bytes))
        assertTrue("every Range must have an explicit end: $ranges", ranges.isNotEmpty() && ranges.all { it.matches(Regex("bytes=\\d+-\\d+")) })
        assertTrue(ranges.size > 5) // ~10 chunks of 1024B
        assertEquals("bytes=0-1023", ranges.first())
        Unit
    }

    @Test
    fun resumeFromPartialPartAppendsFromExactOffset() = runBlocking {
        val (d, ranges) = rangeDispatcher()
        server.dispatcher = d
        val url = server.url("/cdn1").toString()
        val part = File(dir, "a.part")
        part.writeBytes(bytes.copyOfRange(0, 2300))

        val out = downloader(SingleStreamGateway(url)).downloadToPart(
            YouTubeLinks.linkUrl("u1LVuksdknk", 140), part,
        )
        assertEquals(YouTubeChunkedDownloader.Status.COMPLETE, out.status)
        assertTrue(part.readBytes().contentEquals(bytes))
        assertEquals("first request starts at exact .part length 2300", "bytes=2300-3323", ranges.first())
        Unit
    }

    @Test
    fun refreshOn403KeepsSameItagAndExactOffsets() = runBlocking {
        val firstUrl = server.url("/u1").toString()
        val secondUrl = server.url("/u2").toString()
        val (d, ranges) = rangeDispatcher(fail403OnceRanges = mutableSetOf("bytes=1024-2047"))
        server.dispatcher = d
        val link = YouTubeLinks.linkUrl("u1LVuksdknk", 140, bytes.size.toLong())
        val part = File(dir, "a.part")

        val out = downloader(SingleStreamGateway(firstUrl, secondUrl)).downloadToPart(link, part)
        assertEquals(YouTubeChunkedDownloader.Status.COMPLETE, out.status)
        assertTrue(part.readBytes().contentEquals(bytes))
        assertEquals(2, ranges.count { it == "bytes=1024-2047" }) // attempted once 403, retried once OK
        Unit
    }

    @Test
    fun sizeMismatchFromDifferentEncodingFailsWithoutSplicingBytes() = runBlocking {
        // Server claims a DIFFERENT total size (like a dubbed track's padded length) than link size.
        val (d, _) = rangeDispatcher(overrideTotal = bytes.size.toLong() + 999)
        server.dispatcher = d
        val url = server.url("/cdn1").toString()
        val link = YouTubeLinks.linkUrl("u1LVuksdknk", 140, bytes.size.toLong())
        val part = File(dir, "a.part")

        val out = downloader(SingleStreamGateway(url)).downloadToPart(link, part)
        assertEquals(YouTubeChunkedDownloader.Status.FAILED, out.status)
        assertFalse("never renames or writes a mismatched-size file", part.exists() && part.length() == bytes.size.toLong() + 999)
        Unit
    }

    @Test
    fun truncatedChunkRetriesAndStillWritesExactFile() = runBlocking {
        val (d, ranges) = rangeDispatcher(truncateFirstOnce = mutableSetOf("bytes=2048-3071"))
        server.dispatcher = d
        val url = server.url("/cdn1").toString()
        val part = File(dir, "a.part")

        val out = downloader(SingleStreamGateway(url)).downloadToPart(YouTubeLinks.linkUrl("u1LVuksdknk", 140), part)
        assertEquals(YouTubeChunkedDownloader.Status.COMPLETE, out.status)
        assertTrue(part.readBytes().contentEquals(bytes))
        assertEquals(2, ranges.count { it == "bytes=2048-3071" })
        Unit
    }
}
