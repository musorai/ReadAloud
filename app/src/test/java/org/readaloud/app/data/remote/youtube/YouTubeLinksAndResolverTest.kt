// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.youtube

import java.util.concurrent.atomic.AtomicInteger
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class YouTubeLinksTest {

    @Test
    fun linkUrlRoundTripsItagAndSize() {
        val url = YouTubeLinks.linkUrl("u1LVuksdknk", 140, 419325448L)
        assertEquals("https://www.youtube.com/readaloud-link/u1LVuksdknk/140?size=419325448", url)
        val parsed = YouTubeLinks.parseLinkUrl(url.toHttpUrl())
        assertNotNull(parsed)
        assertEquals("u1LVuksdknk", parsed!!.videoId)
        assertEquals(140, parsed.itag)
        assertEquals(419325448L, parsed.expectedSizeBytes)
    }

    @Test
    fun parseLinkRejectsMalformedPaths() {
        listOf(
            "/readaloud-link/short/140",
            "/readaloud-link/u1LVuksdknk/-1",
            "/readaloud-link/u1LVuksdknk/140/extra",
            "/other-path/u1LVuksdknk/140",
        ).forEach { path ->
            val u = "https://www.youtube.com$path".toHttpUrl()
            assertNull("expected null for $path", YouTubeLinks.parseLinkUrl(u))
        }
    }

    @Test
    fun extractIdsFromUrlsAndBareValues() {
        assertEquals("u1LVuksdknk", YouTubeLinks.extractVideoId("u1LVuksdknk"))
        assertEquals("u1LVuksdknk", YouTubeLinks.extractVideoId("https://www.youtube.com/watch?v=u1LVuksdknk&t=10s"))
        assertEquals("u1LVuksdknk", YouTubeLinks.extractVideoId("https://youtu.be/u1LVuksdknk?si=abc"))
        assertEquals("u1LVuksdknk", YouTubeLinks.extractVideoId("youtube.com/shorts/u1LVuksdknk"))
        assertNull(YouTubeLinks.extractVideoId("https://example.com/watch?v=u1LVuksdknk"))
        assertNull(YouTubeLinks.extractVideoId("not-a-video-id"))

        assertEquals("PL6caGRBUYZCmgDGM2RK6mxKB9jG_ccmm3", YouTubeLinks.extractPlaylistId("PL6caGRBUYZCmgDGM2RK6mxKB9jG_ccmm3"))
        assertEquals(
            "PL6caGRBUYZCmgDGM2RK6mxKB9jG_ccmm3",
            YouTubeLinks.extractPlaylistId("https://www.youtube.com/playlist?list=PL6caGRBUYZCmgDGM2RK6mxKB9jG_ccmm3"),
        )
        assertEquals(
            "PL6caGRBUYZCmgDGM2RK6mxKB9jG_ccmm3",
            YouTubeLinks.extractPlaylistId("https://www.youtube.com/watch?v=u1LVuksdknk&list=PL6caGRBUYZCmgDGM2RK6mxKB9jG_ccmm3"),
        )
        assertNull(YouTubeLinks.extractPlaylistId("https://www.youtube.com/watch?v=u1LVuksdknk"))
    }

    @Test
    fun canonicalUrlsAndThumbnailsAreStable() {
        assertEquals("https://www.youtube.com/watch?v=u1LVuksdknk", YouTubeLinks.canonicalUrlForBookId("ytv_u1LVuksdknk"))
        assertEquals("https://www.youtube.com/playlist?list=PL1234567890abc", YouTubeLinks.canonicalUrlForBookId("ytp_PL1234567890abc"))
        assertNull(YouTubeLinks.canonicalUrlForBookId("12345"))
        assertEquals("https://i.ytimg.com/vi/u1LVuksdknk/hqdefault.jpg", YouTubeLinks.thumbnailUrl("u1LVuksdknk"))
    }
}

class YouTubeStreamResolverTest {

    private val videoId = "u1LVuksdknk"

    private class FakeGateway : YouTubeExtractorGateway {
        var calls = AtomicInteger(0)
        var streams: List<YouTubeAudioVariant> = listOf(
            YouTubeAudioVariant(139, true, 48, true, "https://cdn.example/v/139?expire=1797999999", 158_000_000),
            YouTubeAudioVariant(140, true, 128, true, "https://cdn.example/v/140?expire=1797999999", 419_000_000),
            YouTubeAudioVariant(251, false, 160, true, "https://cdn.example/v/251", 200_000_000),
        )
        override fun videoInfo(videoId: String): YouTubeVideoInfo {
            calls.incrementAndGet()
            return YouTubeVideoInfo(videoId, "Title", "Uploader", null, 25910, 100, true, false, emptyList(), streams)
        }
        override fun search(query: String) = throw UnsupportedOperationException()
        override fun searchNext(query: String, continuationHandle: Any) = throw UnsupportedOperationException()
        override fun playlistPage(playlistUrl: String) = throw UnsupportedOperationException()
        override fun playlistNextPage(playlistUrl: String, continuationHandle: Any) = throw UnsupportedOperationException()
    }

    @Test
    fun itagZeroPrefers140Then139AndCachesUntilExpiry() {
        var now = 1_000_000L
        val gw = FakeGateway()
        val resolver = YouTubeStreamResolver(gw) { now }
        // Force expire param relative to our synthetic clock (now=1e6) — expire=1797999999 is huge so clamps to MAX_CACHE_TTL (5h).
        assertEquals(140, resolver.resolve(videoId, 0).itag)
        assertEquals(140, resolver.resolve(videoId, 0).itag)
        assertEquals(1, gw.calls.get())

        gw.streams = gw.streams.filter { it.itag != 140 }
        // Cached still returns 140 until force refresh:
        assertEquals(140, resolver.resolve(videoId, 0).itag)
        assertEquals(139, resolver.resolve(videoId, 0, forceRefresh = true).itag)
        assertEquals(2, gw.calls.get())
    }

    @Test
    fun nonZeroItagIsStrictlyPinned() {
        val gw = FakeGateway()
        val resolver = YouTubeStreamResolver(gw)
        assertEquals(139, resolver.resolve(videoId, 139).itag)
        assertEquals(139, resolver.resolve(videoId, 139, forceRefresh = true).itag)
        assertThrows(YouTubeStreamUnavailableException::class.java) {
            resolver.resolve(videoId, 251) // Opus exists in raw table but is NOT progressive M4A
        }
        assertThrows(YouTubeStreamUnavailableException::class.java) {
            resolver.resolve(videoId, 999)
        }
    }

    @Test
    fun resumeWithStickyItagRefusesEncodingChange() {
        val gw = FakeGateway()
        val resolver = YouTubeStreamResolver(gw)
        val first = resolver.resolve(videoId, 0)
        assertEquals(140, first.itag)

        // Simulate 140 disappearing on refresh:
        gw.streams = gw.streams.filter { it.itag != 140 }
        assertThrows(YouTubeStreamUnavailableException::class.java) {
            resolver.resolve(videoId, 0, forceRefresh = true, requireSameStickyItag = true)
        }
        // Fresh start (non-resume) may use 139 and updates sticky choice:
        assertEquals(139, resolver.resolve(videoId, 0, forceRefresh = true, requireSameStickyItag = false).itag)
    }

    @Test
    fun noProgressiveM4aThrowsTypedFailure() {
        val gw = FakeGateway()
        gw.streams = listOf(YouTubeAudioVariant(18, false, 0, true, "https://cdn.example/18", 1000))
        val resolver = YouTubeStreamResolver(gw)
        assertThrows(YouTubeStreamUnavailableException::class.java) { resolver.resolve(videoId, 0) }
    }

    @Test
    fun invalidateOnlyDropsMatchingUrl() {
        var now = 1_000_000L
        val gw = FakeGateway()
        val resolver = YouTubeStreamResolver(gw) { now }
        val a = resolver.resolve(videoId, 140)
        resolver.invalidate(videoId, expectedUrl = "https://cdn.example/other")
        resolver.resolve(videoId, 140)
        assertEquals(1, gw.calls.get()) // not invalidated
        resolver.invalidate(videoId, expectedUrl = a.url)
        resolver.resolve(videoId, 140)
        assertEquals(2, gw.calls.get()) // invalidated once
    }
}
