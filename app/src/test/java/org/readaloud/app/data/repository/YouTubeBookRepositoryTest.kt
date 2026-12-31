// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.remote.RateLimitException
import org.readaloud.app.data.remote.youtube.YouTubeAudioVariant
import org.readaloud.app.data.remote.youtube.YouTubeExtractorGateway
import org.readaloud.app.data.remote.youtube.YouTubeHttpClient
import org.readaloud.app.data.remote.youtube.YouTubeListItem
import org.readaloud.app.data.remote.youtube.YouTubeListKind
import org.readaloud.app.data.remote.youtube.YouTubePlaylistPage
import org.readaloud.app.data.remote.youtube.YouTubeSearchPage
import org.readaloud.app.data.remote.youtube.YouTubeSegment
import org.readaloud.app.data.remote.youtube.YouTubeStreamResolver
import org.readaloud.app.data.remote.youtube.YouTubeStreamUnavailableException
import org.readaloud.app.data.remote.youtube.YouTubeVideoInfo
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.testing.FakeBookCache
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao

class YouTubeBookRepositoryTest {

    private class FakeSearchCacheDao : SearchCacheDao {
        val cache = mutableMapOf<String, SearchCacheEntity>()
        override suspend fun getFresh(key: String, minCachedAt: Long) =
            cache[key]?.takeIf { it.cachedAt >= minCachedAt }
        override suspend fun getAny(key: String) = cache[key]
        override suspend fun upsert(entry: SearchCacheEntity) { cache[entry.key] = entry }
        override suspend fun deleteExpired(maxAge: Long) {}
        override suspend fun clear() { cache.clear() }
    }

    private class FakeGateway : YouTubeExtractorGateway {
        val videos = mutableMapOf<String, YouTubeVideoInfo>()
        val playlists = mutableMapOf<String, YouTubePlaylistPage>()
        val playlistNext = mutableMapOf<String, MutableList<YouTubePlaylistPage>>()
        val searchPagesByHandle = mutableMapOf<String, YouTubeSearchPage>()
        var firstSearchPage: YouTubeSearchPage = YouTubeSearchPage(emptyList(), null)
        var videoCalls = 0
        var searchCalls = 0
        var searchNextCalls = 0
        var failSearchWith: Exception? = null

        override fun search(query: String): YouTubeSearchPage {
            searchCalls++
            failSearchWith?.let { throw it }
            return firstSearchPage
        }

        override fun searchNext(query: String, continuationHandle: Any): YouTubeSearchPage {
            searchNextCalls++
            failSearchWith?.let { throw it }
            return searchPagesByHandle[continuationHandle.toString()]
                ?: error("no fake page for handle $continuationHandle")
        }

        override fun videoInfo(videoId: String): YouTubeVideoInfo {
            videoCalls++
            return videos[videoId] ?: throw YouTubeStreamUnavailableException("no fake video $videoId")
        }

        override fun playlistPage(playlistUrl: String): YouTubePlaylistPage {
            val id = playlistUrl.substringAfter("list=")
            return playlists[playlistUrl] ?: playlists[id]
                ?: throw YouTubeStreamUnavailableException("no fake playlist $playlistUrl")
        }

        override fun playlistNextPage(playlistUrl: String, continuationHandle: Any): YouTubePlaylistPage {
            val id = playlistUrl.substringAfter("list=")
            val list = playlistNext[playlistUrl] ?: playlistNext[id]
            return list?.removeAt(0) ?: throw YouTubeStreamUnavailableException("no fake next playlist page")
        }
    }

    private val fakeBooks = FakeBookDao()
    private val fakeChapters = FakeChapterDao()
    private val fakeCache = FakeSearchCacheDao()
    private lateinit var gateway: FakeGateway
    private lateinit var repo: YouTubeBookRepository

    @Before
    fun setUp() {
        gateway = FakeGateway()
        val httpClient = YouTubeHttpClient(YouTubeStreamResolver(gateway))
        repo = YouTubeBookRepository(httpClient, fakeBooks, fakeChapters, fakeCache, FakeBookCache(fakeBooks, fakeChapters), Json { ignoreUnknownKeys = true })
    }

    private fun m4a(itag: Int, size: Long = 10_000_000L) =
        YouTubeAudioVariant(itag, isM4a = true, bitrate = if (itag == 140) 128 else 48, isProgressive = true, contentUrl = "https://r$itag---sn-x.googlevideo.com/videoplayback?itag=$itag&expire=1797999999", byteLength = size)

    private fun videoItem(id: String, title: String = "Book", durSec: Long = 600, videoStream: Boolean = true, short: Boolean = false) =
        YouTubeListItem(
            id = id,
            title = title,
            kind = YouTubeListKind.VIDEO,
            durationSec = durSec,
            isVideoStream = videoStream,
            isShortForm = short,
            uploaderName = "UploaderChannel",
            thumbnails = listOf("https://i.ytimg.com/vi/$id/hqdefault.jpg"),
            url = "https://www.youtube.com/watch?v=$id",
        )

    @Test
    fun singleVideoWithMarkersMapsSharedLinkUrlAndOffsets() = runBlocking<Unit> {
        gateway.videos["u1LVuksdknk"] = YouTubeVideoInfo(
            id = "u1LVuksdknk", title = "Think Faster Talk Smarter", uploaderName = "Channel",
            description = "Desc", durationSec = 2400, viewCount = 12_345, isVod = true, isShortForm = false,
            segments = listOf(YouTubeSegment("Intro", 0), YouTubeSegment("Ch 1", 600), YouTubeSegment("Ch 2", 1500)),
            audioStreams = listOf(m4a(139), m4a(140, 419_325_448)),
        )
        val d = repo.getBookDetails("ytv_u1LVuksdknk", BookSource.YOUTUBE)
        assertEquals(3, d.chapters.size)
        assertFalse(d.fromCache)
        assertEquals("Think Faster Talk Smarter", d.book.title)
        assertEquals("Channel", d.book.author)
        assertEquals(NarrationType.UNKNOWN, d.book.narrationType)
        assertNull(d.book.listenersCount)
        assertNull(d.book.rating)
        val urls = d.chapters.map { it.audioUrl }.toSet()
        assertEquals(1, urls.size)
        assertTrue(urls.first().contains("/readaloud-link/u1LVuksdknk/140?size=419325448"))
        assertEquals(listOf(0L, 600_000L, 1_500_000L), d.chapters.map { it.startOffsetMs })
        assertEquals(listOf(600_000L, 900_000L, 900_000L), d.chapters.map { it.durationMs })
        assertEquals(listOf(1, 2, 3), d.chapters.map { it.position })
        assertTrue(d.chapters.none { it.locked })

        // Simulated downloaded localPath must survive a fresh detail re-cache:
        fakeChapters.chapters.replaceAll { e -> e.copy(isDownloaded = true, localPath = "/files/${e.id}.m4a") }
        val refreshed = repo.getBookDetails("ytv_u1LVuksdknk", BookSource.YOUTUBE)
        assertTrue(refreshed.chapters.all { it.localPath != null })
    }

    @Test
    fun singleVideoWithoutMarkersFallsBackToOneChapter() = runBlocking<Unit> {
        gateway.videos["u1LVuksdknk"] = YouTubeVideoInfo(
            id = "u1LVuksdknk", title = "No Chapters Video", uploaderName = "Ch", description = null,
            durationSec = 25_910, viewCount = 1, isVod = true, isShortForm = false,
            segments = emptyList(), audioStreams = listOf(m4a(140)),
        )
        val d = repo.getBookDetails("u1LVuksdknk", BookSource.YOUTUBE)
        assertEquals(1, d.chapters.size)
        assertEquals("ytv_u1LVuksdknk:0", d.chapters[0].id)
        assertEquals(0L, d.chapters[0].startOffsetMs)
        assertEquals(25_910_000L, d.chapters[0].durationMs)
        assertEquals("u1LVuksdknk", d.book.id.removePrefix("ytv_"))
    }

    @Test
    fun fallsBackToItag139AndRejectsMissingM4aAndNonVod() = runBlocking<Unit> {
        gateway.videos["aaaaaaaaaaa"] = YouTubeVideoInfo(
            "aaaaaaaaaaa", "139 only", "u", null, 1000, 1, true, false, emptyList(), listOf(m4a(139), m4a(140).copy(isProgressive = false)),
        )
        val d139 = repo.getBookDetails("ytv_aaaaaaaaaaa", BookSource.YOUTUBE)
        assertTrue(d139.chapters[0].audioUrl.contains("/139"))

        gateway.videos["bbbbbbbbbbb"] = YouTubeVideoInfo(
            "bbbbbbbbbbb", "Opus only", "u", null, 1000, 1, true, false, emptyList(),
            listOf(YouTubeAudioVariant(251, false, 160, true, "https://cdn/x", 1000)),
        )
        assertThrows(YouTubeStreamUnavailableException::class.java) {
            runBlocking { repo.getBookDetails("ytv_bbbbbbbbbbb", BookSource.YOUTUBE) }
        }

        gateway.videos["ccccccccccc"] = YouTubeVideoInfo(
            "ccccccccccc", "Live", "u", null, 1000, 1, isVod = false, isShortForm = false, emptyList(), listOf(m4a(140)),
        )
        assertThrows(YouTubeStreamUnavailableException::class.java) {
            runBlocking { repo.getBookDetails("ytv_ccccccccccc", BookSource.YOUTUBE) }
        }
    }

    @Test
    fun playlistBecomesOneBookWithChaptersAndSkipsUnplayableItemsWithoutStreamCalls() = runBlocking<Unit> {
        val plId = "PL1234567890abc"
        gateway.playlists[plId] = YouTubePlaylistPage(
            title = "Full Book Chapters", uploaderName = "BookChannel", description = "Playlist desc", streamCount = 5,
            items = listOf(
                videoItem("vid00000001", "Chapter 1", 100),
                videoItem("del00000000", "Deleted", 0), // deleted/0s -> skipped
                videoItem("short000000", "Short", 30, short = true), // short -> skipped
                YouTubeListItem("PLother000000", "Other", YouTubeListKind.OTHER, 0, false, false, null, emptyList(), ""), // other -> skipped
            ),
            continuationHandle = "pl-page2",
        )
        gateway.playlistNext[plId] = mutableListOf(
            YouTubePlaylistPage("", null, null, 0, listOf(videoItem("vid00000002", "Chapter 2", 200)), "pl-page3"),
            YouTubePlaylistPage("", null, null, 0, listOf(videoItem("vid00000003", "Chapter 3", 50)), null),
        )
        val d = repo.getBookDetails("ytp_$plId", BookSource.YOUTUBE)
        assertEquals("ytp_$plId", d.book.id)
        assertEquals("Full Book Chapters", d.book.title)
        assertEquals(3, d.chapters.size)
        assertEquals(listOf("Chapter 1", "Chapter 2", "Chapter 3"), d.chapters.map { it.title })
        assertEquals(350_000L, d.book.durationMs)
        assertEquals(3, d.chapters.map { it.audioUrl }.toSet().size) // distinct per-video links -> separate download units
        assertTrue(d.chapters.all { it.audioUrl.contains("/readaloud-link/") && it.audioUrl.endsWith("/0") })
        assertTrue(d.chapters.all { !it.locked && it.startOffsetMs == 0L })
        assertEquals(0, gateway.videoCalls) // lazy per-video stream resolution on playback, not N+1 upfront
    }

    @Test
    fun searchFiltersMapsAndPaginatesWithNumericFederationCursor() = runBlocking<Unit> {
        val plId = "PL1234567890abc"
        gateway.firstSearchPage = YouTubeSearchPage(
            items = listOf(
                videoItem("u1LVuksdknk", "Full Book", 25_910),
                videoItem("short000001", "Short clip", 30),
                videoItem("live0000001", "Live stream", 0, videoStream = false),
                YouTubeListItem(plId, "Book playlist", YouTubeListKind.PLAYLIST, 0, false, false, "PL owner", listOf("https://i.ytimg.com/p.jpg"), "https://www.youtube.com/playlist?list=$plId", 12),
            ),
            continuationHandle = "page1-token",
        )
        gateway.searchPagesByHandle["page1-token"] = YouTubeSearchPage(
            listOf(videoItem("second00001", "Another book", 3600)), null,
        )

        val p0 = repo.search(SearchQuery("think faster", BookSource.YOUTUBE, page = 0))
        assertEquals(2, p0.books.size)
        assertEquals("ytv_u1LVuksdknk", p0.books[0].id)
        assertEquals(25_910_000L, p0.books[0].durationMs)
        assertEquals("ytp_$plId", p0.books[1].id)
        assertTrue(p0.fullPage)
        assertEquals("1", p0.nextCursor)
        assertFalse(p0.fromCache)

        val p1 = repo.search(SearchQuery("think faster", BookSource.YOUTUBE, page = 1))
        assertEquals(1, p1.books.size)
        assertEquals("ytv_second00001", p1.books[0].id)
        assertFalse(p1.fullPage)
        assertNull(p1.nextCursor)
        assertEquals(1, gateway.searchNextCalls)
    }

    @Test
    fun coldPaginationWalksFromPageZero() = runBlocking<Unit> {
        gateway.firstSearchPage = YouTubeSearchPage(listOf(videoItem("video000001", "P0", 500)), "h1")
        gateway.searchPagesByHandle["h1"] = YouTubeSearchPage(listOf(videoItem("video000002", "P1", 500)), "h2")
        gateway.searchPagesByHandle["h2"] = YouTubeSearchPage(listOf(videoItem("video000003", "P2", 500)), null)

        val p2 = repo.search(SearchQuery("cold walk", BookSource.YOUTUBE, page = 2))
        assertEquals(listOf("ytv_video000003"), p2.books.map { it.id })
        assertFalse(p2.fullPage)
        assertNull(p2.nextCursor)
        assertEquals(2, gateway.searchNextCalls)
    }

    @Test
    fun searchFailureThrowsWithoutCacheAndReturnsCachedOnFailureWithIt() = runBlocking<Unit> {
        gateway.failSearchWith = RuntimeException("boom")
        assertThrows(YouTubeStreamUnavailableException::class.java) {
            runBlocking { repo.search(SearchQuery("nothing cached", BookSource.YOUTUBE)) }
        }

        gateway.failSearchWith = null
        gateway.firstSearchPage = YouTubeSearchPage(listOf(videoItem("u1LVuksdknk", "Cached book", 5000)), null)
        val fresh = repo.search(SearchQuery("cached q", BookSource.YOUTUBE, page = 0, useQueryCache = true))
        assertFalse(fresh.fromCache)

        // TTL hit does not call gateway:
        val callsBefore = gateway.searchCalls
        val ttlHit = repo.search(SearchQuery("cached q", BookSource.YOUTUBE, page = 0, useQueryCache = true))
        assertTrue(ttlHit.fromCache)
        assertEquals(callsBefore, gateway.searchCalls)

        // Stale cache + failing network -> cached fallback flagged fromCache:
        val staleEntry = fakeCache.cache.values.first()
        fakeCache.cache[staleEntry.key] = staleEntry.copy(cachedAt = 1L)
        gateway.failSearchWith = RuntimeException("offline")
        val offlineHit = repo.search(SearchQuery("cached q", BookSource.YOUTUBE, page = 0, useQueryCache = true))
        assertTrue(offlineHit.fromCache)
        assertEquals(1, offlineHit.books.size)
    }

    @Test
    fun rateLimitExceptionPropagatesUnwrapped() = runBlocking<Unit> {
        gateway.failSearchWith = RateLimitException(60)
        assertThrows(RateLimitException::class.java) {
            runBlocking { repo.search(SearchQuery("rate", BookSource.YOUTUBE)) }
        }
    }

    @Test
    fun pastedUrlsResolveDirectlyWithoutTextSearch() = runBlocking<Unit> {
        gateway.videos["u1LVuksdknk"] = YouTubeVideoInfo(
            "u1LVuksdknk", "Pasted book", "Uploader", "d", 5000, 99, true, false, emptyList(), listOf(m4a(140)),
        )
        val videoPage = repo.search(SearchQuery("https://youtu.be/u1LVuksdknk", BookSource.YOUTUBE))
        assertEquals(1, videoPage.books.size)
        assertEquals("ytv_u1LVuksdknk", videoPage.books[0].id)
        assertFalse(videoPage.fullPage)
        assertEquals(0, gateway.searchCalls)

        val plId = "PL1234567890abc"
        gateway.playlists[plId] = YouTubePlaylistPage(
            "Pasted playlist", "Uploader", null, 2,
            listOf(videoItem("vid00000001", "A", 100)), null,
        )
        val plPage = repo.search(SearchQuery("https://www.youtube.com/playlist?list=$plId", BookSource.YOUTUBE))
        assertEquals(1, plPage.books.size)
        assertEquals("ytp_$plId", plPage.books[0].id)
        assertEquals(0, gateway.searchCalls)
    }

    @Test
    fun bookmarksCacheAndNewReleasesContracts() = runBlocking<Unit> {
        gateway.videos["u1LVuksdknk"] = YouTubeVideoInfo(
            "u1LVuksdknk", "Bookmarked", "Uploader", null, 5000, 99, true, false, emptyList(), listOf(m4a(140)),
        )
        val d = repo.getBookDetails("ytv_u1LVuksdknk", BookSource.YOUTUBE)
        repo.setBookmarked(d.book, true)
        // Shared FakeBookDao stubs bookmark observation; exercise method without throwing.
        assertTrue(repo.getBookmarks().first().isEmpty())
        assertNotNull(repo.getCachedBook("ytv_u1LVuksdknk", BookSource.YOUTUBE))
        assertEquals(d.chapters.size, repo.getCachedDetails("ytv_u1LVuksdknk", BookSource.YOUTUBE)?.chapters?.size)
        assertNull(repo.getCachedDetails("missing", BookSource.YOUTUBE))

        val nr = repo.getNewReleases(BookSource.YOUTUBE, 0, null)
        assertTrue(nr.books.isEmpty())
        assertFalse(nr.fullPage)
    }
    @Test
    fun multiDubStreamsPickOriginalTrackConsistentlyForLinkAndResolver(): Unit = runBlocking {
        val vid = "ddddddddddd"
        val variants = listOf(
            YouTubeAudioVariant(140, true, 128, true, "https://cdn.example/de140", 11_744_200, audioTrackId = "de-DE.10", audioTrackType = "DUBBED", isAutoDubbed = true),
            YouTubeAudioVariant(139, true, 48, true, "https://cdn.example/de139", 5_000_000, audioTrackId = "de-DE.10", audioTrackType = "DUBBED", isAutoDubbed = true),
            YouTubeAudioVariant(140, true, 128, true, "https://cdn.example/en140", 11_743_449, audioTrackId = "en-US.4", audioTrackType = "ORIGINAL", isAutoDubbed = false),
            YouTubeAudioVariant(139, true, 48, true, "https://cdn.example/en139", 4_900_000, audioTrackId = "en-US.4", audioTrackType = "ORIGINAL", isAutoDubbed = false),
        )
        gateway.videos[vid] = YouTubeVideoInfo(vid, "Multi dub", "Chan", null, 726, 10, true, false, emptyList(), variants)
        val d = repo.getBookDetails("ytv_$vid", BookSource.YOUTUBE)
        assertEquals(1, d.chapters.size)
        val linkUrl = d.chapters[0].audioUrl
        assertTrue("link pins original itag and size: $linkUrl", linkUrl.contains("/140?size=11743449"))

        // Resolve through the SAME resolver the media link interceptor uses:
        val resolved = YouTubeStreamResolver(gateway).resolve(vid, 140)
        assertEquals("https://cdn.example/en140", resolved.url)
        assertEquals(11_743_449L, resolved.contentLength)
        // And auto itag=0 also picks original track's 140, never a dub:
        assertEquals("https://cdn.example/en140", YouTubeStreamResolver(gateway).resolve(vid, 0).url)
    }
}
