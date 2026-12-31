// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import android.content.Context
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.remote.youtube.YouTubeAudioVariant
import org.readaloud.app.data.remote.youtube.YouTubeExtractorGateway
import org.readaloud.app.data.remote.youtube.YouTubeHttpClient
import org.readaloud.app.data.remote.youtube.YouTubeLinks
import org.readaloud.app.data.remote.youtube.YouTubeStreamResolver

/**
 * Deterministic on-device tests for YouTube playback plumbing (MockWebServer
 * serves a real 12s AAC/M4A tone fixture with HTTP Range + 302 redirect support;
 * the only fake is the `YouTubeExtractorGateway` that would otherwise call
 * NewPipeExtractor against live YouTube).
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class YoutubePlaybackDataSourceTest {

    private lateinit var server: MockWebServer
    private lateinit var audioBytes: ByteArray
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val targetUrl get() = server.url("/m4a/redirect-target").toString()

    private inner class FakeGateway : YouTubeExtractorGateway {
        override fun videoInfo(videoId: String) = YouTubeVideoInfoForTest(videoId).also { videoCalls++ }
        var videoCalls = 0

        private fun YouTubeVideoInfoForTest(videoId: String) = org.readaloud.app.data.remote.youtube.YouTubeVideoInfo(
            id = videoId, title = "Test tone", uploaderName = "Test", description = null,
            durationSec = 12, viewCount = 0, isVod = true, isShortForm = false,
            segments = emptyList(),
            audioStreams = listOf(
                YouTubeAudioVariant(140, true, 64, true, server.url("/m4a/redirect").toString(), audioBytes.size.toLong()),
            ),
        )
        override fun search(query: String) = throw UnsupportedOperationException()
        override fun searchNext(query: String, continuationHandle: Any) = throw UnsupportedOperationException()
        override fun playlistPage(playlistUrl: String) = throw UnsupportedOperationException()
        override fun playlistNextPage(playlistUrl: String, continuationHandle: Any) = throw UnsupportedOperationException()
    }

    private inner class RangeToneDispatcher : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            if (path == "/m4a/redirect") {
                return MockResponse().setResponseCode(302).setHeader("Location", targetUrl).setBody("")
            }
            if (path != "/m4a/redirect-target") return MockResponse().setResponseCode(404)
            val range = request.getHeader("Range")
            if (range != null && range.startsWith("bytes=")) {
                val parts = range.removePrefix("bytes=").split("-")
                val start = parts[0].toLongOrNull() ?: 0L
                val end = (if (parts.size > 1 && parts[1].isNotBlank()) parts[1].toLong() else (audioBytes.size - 1).toLong())
                    .coerceAtMost((audioBytes.size - 1).toLong())
                val slice = audioBytes.copyOfRange(start.toInt(), (minOf(end, (audioBytes.size - 1).toLong()) + 1).toInt())
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Type", "audio/mp4")
                    .setHeader("Content-Range", "bytes $start-${start + slice.size - 1}/${audioBytes.size}")
                    .setHeader("Content-Length", slice.size.toString())
                    .setBody(Buffer().write(slice))
            }
            return MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "audio/mp4")
                .setHeader("Content-Length", audioBytes.size.toString())
                .setBody(Buffer().write(audioBytes))
        }
    }

    @Before
    fun setUp() {
        audioBytes = InstrumentationRegistry.getInstrumentation().context.assets.open("youtube/tone12s.m4a").use { it.readBytes() }
        server = MockWebServer()
        server.dispatcher = RangeToneDispatcher()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun makeYoutubeClient(gateway: FakeGateway): YouTubeHttpClient =
        YouTubeHttpClient(YouTubeStreamResolver(gateway))

    @Test
    fun factoryRoutesLinkUrlThroughYoutubeMediaClientWithRangeAndRedirect() {
        val ytClient = makeYoutubeClient(FakeGateway())
        val factory = ReadAloudDataSourceFactory(
            context,
            OkHttpClient.Builder().build(),
            litresMediaClient = null,
            youtubeMediaClient = ytClient.mediaClient,
        )
        val link = YouTubeLinks.linkUrl("u1LVuksdknk", 140)
        val dataSource = factory.createDataSource()
        val opened = dataSource.open(DataSpec.Builder().setUri(link).setPosition(4096).setLength(2048).build())
        val buf = ByteArray(2048)
        var readTotal = 0
        while (readTotal < 2048) {
            val n = dataSource.read(buf, readTotal, 2048 - readTotal)
            if (n == -1) break
            readTotal += n
        }
        dataSource.close()

        assertEquals(2048L, opened)
        assertEquals(2048, readTotal)
        assertArrayEquals(audioBytes.copyOfRange(4096, 6144), buf)
        // Requests: 1) /m4a/redirect (302), 2) /m4a/redirect-target (206) with Range preserved:
        val r1 = server.takeRequest()
        val r2 = server.takeRequest()
        assertEquals("/m4a/redirect", r1.requestUrl!!.encodedPath)
        assertEquals("/m4a/redirect-target", r2.requestUrl!!.encodedPath)
        assertNotNull("Range header must survive googlevideo 302 redirect", r2.getHeader("Range"))
        assertTrue(r2.getHeader("Range")!!.startsWith("bytes=4096-"))
    }

    @Test
    fun timestampOffsetChaptersAutoAdvanceAtChapterBoundaryOnMedia3() {
        val ytClient = makeYoutubeClient(FakeGateway())
        val factory = ReadAloudDataSourceFactory(
            context,
            OkHttpClient.Builder().build(),
            litresMediaClient = null,
            youtubeMediaClient = ytClient.mediaClient,
        )
        val playerError = AtomicReference<String?>(null)
        val holder = AtomicReference<ExoPlayer?>(null)
        val durationAtReady = AtomicReference(0L)
        val posAtReady = AtomicReference(0L)
        val instrumentation = InstrumentationRegistry.getInstrumentation()

        val link = YouTubeLinks.linkUrl("u1LVuksdknk", 140)
        // Same clipping logic as PlaybackService.buildMediaItem for YOUTUBE:
        val items = listOf(0L to 4000L, 4000L to 8000L, 8000L to 12000L).mapIndexed { i, (start, end) ->
            MediaItem.Builder()
                .setUri(link)
                .setMediaId("yt-ch-${i + 1}")
                .setMimeType(MimeTypes.AUDIO_MP4)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(start)
                        .setEndPositionMs(end)
                        .build(),
                )
                .build()
        }

        instrumentation.runOnMainSync {
            val player = ExoPlayer.Builder(context)
                .setMediaSourceFactory(DefaultMediaSourceFactory(factory))
                .build()
            player.addListener(object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    playerError.set("${error.errorCodeName}: ${error.message}")
                }
            })
            player.setMediaItems(items, 0, 0L)
            player.prepare()
            player.playWhenReady = true
            holder.set(player)
        }

        try {
            val deadline = System.currentTimeMillis() + 20_000
            var sawItem2 = false
            var sawDurations = mutableListOf<Long>()
            var positionsAtSecondItem = mutableListOf<Long>()
            while (System.currentTimeMillis() < deadline && playerError.get() == null) {
                val snap = LongArray(4)
                instrumentation.runOnMainSync {
                    val p = holder.get()!!
                    snap[0] = p.currentMediaItemIndex.toLong()
                    snap[1] = p.duration
                    snap[2] = p.currentPosition
                    snap[3] = if (p.playbackState == Player.STATE_READY) 1 else 0
                }
                if (snap[3] == 1L) {
                    if (sawDurations.isEmpty()) {
                        durationAtReady.set(snap[1])
                        posAtReady.set(snap[2])
                    }
                    sawDurations.add(snap[1])
                    positionsAtSecondItem.add(snap[2])
                    if (snap[0] == 1L && snap[2] >= 0L) {
                        // Stay until we see it advance into item 2 or reach 2.5s in item 2
                        if (snap[2] >= 2500L) { sawItem2 = true; break }
                    }
                }
                Thread.sleep(150)
            }
            Log.i(
                "YtClipTest",
                "CLIPPED_OBSERVED durationAtReady=${durationAtReady.get()} posAtReady=${posAtReady.get()} " +
                    "item2DurSample=${sawDurations.takeLast(5)} item2PosSample=${positionsAtSecondItem.takeLast(5)} err=${playerError.get()}",
            )
            assertTrue("no player error expected: ${playerError.get()}", playerError.get() == null)
            assertEquals("clipped chapter duration is chapter length", 4000L, durationAtReady.get())
            assertTrue("position is chapter-relative (starts near 0): ${posAtReady.get()}", posAtReady.get() < 1500L)
            assertTrue("expected chapter 1 to auto-advance to chapter 2 (clipped end boundary)", sawItem2)
        } finally {
            val latch = java.util.concurrent.CountDownLatch(1)
            instrumentation.runOnMainSync { holder.get()?.release(); latch.countDown() }
            latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
        }
    }
}
