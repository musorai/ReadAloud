// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.youtube

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import org.readaloud.app.data.remote.RateLimitException
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.MediaFormat

/** Single typed failure for YouTube stream/catalogue unavailability (IO-shaped so player treats it as IO, never as a format skip). */
class YouTubeStreamUnavailableException(message: String, cause: Throwable? = null) :
    IOException(message, cause)

data class YouTubeAudioVariant(
    val itag: Int,
    val isM4a: Boolean,
    val bitrate: Int,
    val isProgressive: Boolean,
    val contentUrl: String?,
    val byteLength: Long,
    val audioTrackId: String? = null,
    /** AudioTrackType.ORIGINAL name when known; null on single-track responses without audioTrack metadata. */
    val audioTrackType: String? = null,
    val isAutoDubbed: Boolean = false,
)

data class YouTubeSegment(val title: String, val startSec: Int)

data class YouTubeVideoInfo(
    val id: String,
    val title: String,
    val uploaderName: String?,
    val description: String?,
    val durationSec: Long,
    val viewCount: Long,
    val isVod: Boolean,
    val isShortForm: Boolean,
    val segments: List<YouTubeSegment>,
    val audioStreams: List<YouTubeAudioVariant>,
)

enum class YouTubeListKind { VIDEO, PLAYLIST, OTHER }

data class YouTubeListItem(
    val id: String,
    val title: String,
    val kind: YouTubeListKind,
    val durationSec: Long,
    val isVideoStream: Boolean,
    val isShortForm: Boolean,
    val uploaderName: String?,
    val thumbnails: List<String>,
    val url: String,
    val playlistStreamCount: Long = 0,
)

data class YouTubeSearchPage(
    val items: List<YouTubeListItem>,
    val continuationHandle: Any?,
)

data class YouTubePlaylistPage(
    val title: String,
    val uploaderName: String?,
    val description: String?,
    val streamCount: Long,
    val items: List<YouTubeListItem>,
    val continuationHandle: Any?,
)

/** Pure extraction boundary — unit tests fake this interface without NPE statics or Rhino. */
interface YouTubeExtractorGateway {
    fun search(query: String): YouTubeSearchPage
    fun searchNext(query: String, continuationHandle: Any): YouTubeSearchPage
    fun videoInfo(videoId: String): YouTubeVideoInfo
    fun playlistPage(playlistUrl: String): YouTubePlaylistPage
    fun playlistNextPage(playlistUrl: String, continuationHandle: Any): YouTubePlaylistPage
}

/** Production NPE-backed gateway. Anonymous, cookie-free, fixed en-GB/US context for stable parsing. */
class NewPipeYouTubeGateway(private val downloader: Downloader) : YouTubeExtractorGateway {

    private val service by lazy {
        ensureInit()
        NewPipe.getService("YouTube")
    }

    override fun search(query: String): YouTubeSearchPage = guarded {
        val se = service.getSearchExtractor(service.searchQHFactory.fromQuery(query, emptyList(), ""))
        se.fetchPage()
        val p = se.initialPage
        YouTubeSearchPage(
            items = p.items.mapNotNull(::mapItem),
            continuationHandle = p.nextPage,
        )
    }

    override fun searchNext(query: String, continuationHandle: Any): YouTubeSearchPage =
        guarded {
            val page = continuationHandle as? org.schabi.newpipe.extractor.Page
                ?: throw YouTubeStreamUnavailableException("Invalid YouTube continuation handle")
            // YoutubeSearchExtractor.getPage reads only page.url — verified by bytecode; no page-0 fetch needed.
            val se = service.getSearchExtractor(service.searchQHFactory.fromQuery(query, emptyList(), ""))
            val p = se.getPage(page)
            YouTubeSearchPage(
                items = p.items.mapNotNull(::mapItem),
                continuationHandle = p.nextPage,
            )
        }

    override fun videoInfo(videoId: String): YouTubeVideoInfo {
        if (!YouTubeLinks.VIDEO_ID_REGEX.matches(videoId)) {
            throw YouTubeStreamUnavailableException("Malformed YouTube video id: $videoId")
        }
        return guarded {
            val si = StreamInfo.getInfo(service, YouTubeLinks.watchUrl(videoId))
            YouTubeVideoInfo(
                id = videoId,
                title = si.name.orEmpty().ifBlank { videoId },
                uploaderName = si.uploaderName,
                description = si.description?.content(),
                durationSec = si.duration,
                viewCount = si.viewCount,
                isVod = si.streamType == StreamType.VIDEO_STREAM,
                isShortForm = si.isShortFormContent,
                segments = si.streamSegments.orEmpty().map { YouTubeSegment(it.title.orEmpty(), it.startTimeSeconds) },
                audioStreams = si.audioStreams.orEmpty().map { a ->
                    YouTubeAudioVariant(
                        itag = a.itag,
                        isM4a = a.format == MediaFormat.M4A,
                        bitrate = a.averageBitrate,
                        isProgressive = a.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP,
                        contentUrl = a.content,
                        byteLength = a.itagItem?.contentLength ?: -1L,
                        audioTrackId = a.audioTrackId,
                        audioTrackType = a.audioTrackType?.name,
                        isAutoDubbed = a.audioTrackType == AudioTrackType.DUBBED ||
                            (a.itagItem?.isAutoGenerated == true),
                    )
                },
            )
        }
    }

    override fun playlistPage(playlistUrl: String): YouTubePlaylistPage = guarded {
        val pi = PlaylistInfo.getInfo(service, playlistUrl)
        YouTubePlaylistPage(
            title = pi.name.orEmpty().ifBlank { "YouTube playlist" },
            uploaderName = pi.uploaderName,
            description = pi.description?.content(),
            streamCount = pi.streamCount,
            items = pi.relatedItems.mapNotNull { it as? StreamInfoItem }.mapNotNull(::mapVideoItem),
            continuationHandle = pi.nextPage,
        )
    }

    override fun playlistNextPage(playlistUrl: String, continuationHandle: Any): YouTubePlaylistPage =
        guarded {
            val page = continuationHandle as? org.schabi.newpipe.extractor.Page
                ?: throw YouTubeStreamUnavailableException("Invalid playlist continuation handle")
            val more = PlaylistInfo.getMoreItems(service, playlistUrl, page)
            YouTubePlaylistPage(
                title = "",
                uploaderName = null,
                description = null,
                streamCount = 0,
                items = more.items.filterIsInstance<StreamInfoItem>().mapNotNull(::mapVideoItem),
                continuationHandle = more.nextPage,
            )
        }

    private fun mapItem(item: org.schabi.newpipe.extractor.InfoItem): YouTubeListItem? = when (item) {
        is StreamInfoItem -> mapVideoItem(item)
        is PlaylistInfoItem -> {
            val id = YouTubeLinks.extractPlaylistId(item.url) ?: return null
            YouTubeListItem(
                id = id,
                title = item.name.orEmpty(),
                kind = YouTubeListKind.PLAYLIST,
                durationSec = 0,
                isVideoStream = false,
                isShortForm = false,
                uploaderName = item.uploaderName,
                thumbnails = item.thumbnails.orEmpty().map { it.url },
                url = item.url,
                playlistStreamCount = item.streamCount,
            )
        }
        else -> YouTubeListItem(
            id = "",
            title = item.name.orEmpty(),
            kind = YouTubeListKind.OTHER,
            durationSec = 0,
            isVideoStream = false,
            isShortForm = false,
            uploaderName = null,
            thumbnails = emptyList(),
            url = item.url,
        )
    }

    private fun mapVideoItem(item: StreamInfoItem): YouTubeListItem? {
        val videoId = YouTubeLinks.extractVideoId(item.url) ?: return null
        return YouTubeListItem(
            id = videoId,
            title = item.name.orEmpty().ifBlank { videoId },
            kind = YouTubeListKind.VIDEO,
            durationSec = item.duration,
            isVideoStream = item.streamType == StreamType.VIDEO_STREAM,
            isShortForm = item.isShortFormContent,
            uploaderName = item.uploaderName,
            thumbnails = item.thumbnails.orEmpty().map { it.url },
            url = item.url,
        )
    }

    private fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        val rateLimit = findCause<RateLimitException>(e)
        if (rateLimit != null) throw rateLimit
        if (e is YouTubeStreamUnavailableException) throw e
        throw YouTubeStreamUnavailableException("YouTube extraction failed: ${e.message ?: e.javaClass.simpleName}", e)
    }

    private inline fun <reified T : Throwable> findCause(e: Throwable): T? {
        var cur: Throwable? = e
        var hops = 0
        while (cur != null && hops++ < 8) {
            if (cur is T) return cur
            cur = cur.cause
        }
        return null
    }

    private fun ensureInit() {
        if (initialized.get()) return
        synchronized(initLock) {
            if (!initialized.get()) {
                NewPipe.init(downloader, Localization("en", "GB"), ContentCountry("US"))
                initialized.set(true)
            }
        }
    }

    companion object {
        private val initLock = Any()
        private val initialized = AtomicBoolean(false)
    }
}
