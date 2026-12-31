// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.youtube

import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class ResolvedAudio(
    val itag: Int,
    val url: String,
    val contentLength: Long,
    val expiresAtMs: Long,
)

/**
 * Resolves stable link requests to fresh progressive M4A `googlevideo` URLs.
 *
 * - Signed `googlevideo` URLs expire after ~6h and are IP-bound. Cached tables are
 *   kept until 5 minutes before their `expire` parameter (max 5h).
 * - `itag != 0` requests are PINNED: only that exact itag is ever returned, never
 *   substituted with a different encoding (a cross-itag fallback would splice
 *   incompatible bytes into a `.part` Range-resumed download or a seek).
 * - `itag == 0` ("best M4A") prefers 140 then 139 and remembers its chosen itag
 *   per video (`stickyAutoItag`), so subsequent refreshes keep the same encoding.
 * - Single-flight per video ID: concurrent opens of 20 chapters of one video share
 *   one `StreamInfo` fetch.
 */
class YouTubeStreamResolver(
    val gateway: YouTubeExtractorGateway,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private data class CachedFormats(
        val streams: Map<Int, YouTubeAudioVariant>,
        val expiresAtMs: Long,
        val stickyAutoItag: Int?,
    )

    private val lock = Any()
    private val cache = LinkedHashMap<String, CachedFormats>()
    private val videoLocks = ConcurrentHashMap<String, Any>()

    fun resolve(
        videoId: String,
        requestedItag: Int,
        forceRefresh: Boolean = false,
        requireSameStickyItag: Boolean = false,
    ): ResolvedAudio {
        require(YouTubeLinks.VIDEO_ID_REGEX.matches(videoId)) { "Invalid YouTube videoId" }
        require(requestedItag >= 0) { "itag must be >= 0" }
        val vLock = videoLocks.computeIfAbsent(videoId) { Any() }
        synchronized(vLock) {
            val now = clock()
            val cached = synchronized(lock) { cache[videoId] }
            val table = if (!forceRefresh && cached != null && now < cached.expiresAtMs) {
                cached
            } else {
                fetchTable(videoId, preserveStickyFrom = cached?.stickyAutoItag, now = now)
            }

            val chosenItag = if (requestedItag != 0) {
                if (!table.streams.containsKey(requestedItag)) {
                    throw YouTubeStreamUnavailableException(
                        "Progressive M4A itag $requestedItag is not available for $videoId",
                    )
                }
                requestedItag
            } else {
                val priorSticky = cached?.stickyAutoItag ?: table.stickyAutoItag
                if (requireSameStickyItag && priorSticky != null && !table.streams.containsKey(priorSticky)) {
                    throw YouTubeStreamUnavailableException(
                        "Cannot resume $videoId with prior M4A itag $priorSticky (encoding changed mid-download)",
                    )
                }
                val candidate = table.stickyAutoItag?.takeIf { table.streams.containsKey(it) }
                    ?: YouTubeLinks.PREFERRED_M4A_ITAGS.firstOrNull { table.streams.containsKey(it) }
                candidate ?: throw YouTubeStreamUnavailableException(
                    "No progressive M4A audio available for $videoId",
                )
            }

            val variant = table.streams.getValue(chosenItag)
            val url = variant.contentUrl
                ?: throw YouTubeStreamUnavailableException("Missing stream URL for $videoId itag $chosenItag")

            val updated = if (requestedItag == 0 && table.stickyAutoItag != chosenItag) {
                table.copy(stickyAutoItag = chosenItag).also { store(videoId, it) }
            } else {
                table
            }

            return ResolvedAudio(
                itag = chosenItag,
                url = url,
                contentLength = variant.byteLength,
                expiresAtMs = updated.expiresAtMs,
            )
        }
    }

    /** Invalidates cached table for refresh on next resolve (keeps stickyAutoItag choice). */
    fun invalidate(videoId: String, expectedUrl: String? = null) {
        val vLock = videoLocks.computeIfAbsent(videoId) { Any() }
        synchronized(vLock) {
            synchronized(lock) {
                val existing = cache[videoId] ?: return
                if (expectedUrl == null || existing.streams.values.any { it.contentUrl == expectedUrl }) {
                    cache[videoId] = existing.copy(expiresAtMs = 0L)
                }
            }
        }
    }

    private fun fetchTable(videoId: String, preserveStickyFrom: Int?, now: Long): CachedFormats {
        val info = try {
            gateway.videoInfo(videoId)
        } catch (e: YouTubeStreamUnavailableException) {
            throw e
        } catch (e: Exception) {
            throw YouTubeStreamUnavailableException("Stream resolution failed for $videoId: ${e.message}", e)
        }
        val progressiveM4a = preferredM4aVariants(info.audioStreams).associateBy { it.itag }
        if (progressiveM4a.isEmpty()) {
            throw YouTubeStreamUnavailableException("Video $videoId has no progressive M4A audio stream")
        }
        val sticky = preserveStickyFrom?.takeIf { progressiveM4a.containsKey(it) }
        val table = CachedFormats(
            streams = progressiveM4a,
            expiresAtMs = computeExpiry(progressiveM4a.values.mapNotNull { it.contentUrl }, now),
            stickyAutoItag = sticky,
        )
        store(videoId, table)
        return table
    }

    private fun store(videoId: String, table: CachedFormats) {
        synchronized(lock) {
            cache[videoId] = table
            while (cache.size > MAX_CACHED_VIDEOS) {
                val eldest = cache.entries.iterator().let { if (it.hasNext()) it.next() else null } ?: break
                cache.remove(eldest.key)
            }
        }
    }

    private fun computeExpiry(urls: List<String>, now: Long): Long {
        val expires = urls.mapNotNull { url ->
            url.toHttpUrlOrNull()?.queryParameter("expire")?.toLongOrNull()
                ?.times(1_000L)
                ?.minus(EXPIRY_SAFETY_MARGIN_MS)
        }
        val raw = expires.minOrNull() ?: (now + DEFAULT_CACHE_TTL_MS)
        return raw.coerceIn(now + MIN_CACHE_TTL_MS, now + MAX_CACHE_TTL_MS)
    }

    companion object {
        private const val EXPIRY_SAFETY_MARGIN_MS = 5 * 60_000L

        /**
         * YouTube multi-dub uploads return ONE `AudioStream` per (itag, audioTrack)
         * pair — e.g. 12 itag-140 entries where 11 are auto-dubbed languages
         * (German, Spanish, …) and one is `ORIGINAL`. Deduping by itag alone picks
         * an arbitrary language track AND mismatches byte sizes (dubs are padded
         * differently from the original).
         *
         * Select ONE track group (prefer `ORIGINAL` audioTrackType, else non-auto-dubbed,
         * else first group) and return its progressive M4A formats. Both the detail
         * mapper and the stream resolver MUST use this exact selector so link URLs
         * and resolved streams always refer to the same track and byte length.
         * Null `audioTrackId` (single-track videos) forms one shared group.
         */
        fun preferredM4aVariants(streams: List<YouTubeAudioVariant>): List<YouTubeAudioVariant> {
            val m4a = streams.filter { it.isM4a && it.isProgressive && !it.contentUrl.isNullOrBlank() }
            if (m4a.isEmpty()) return emptyList()
            val groups = LinkedHashMap<String, MutableList<YouTubeAudioVariant>>()
            m4a.forEach { v -> groups.getOrPut(v.audioTrackId ?: "__default__") { mutableListOf() }.add(v) }
            val preferred = groups.values.firstOrNull { g -> g.any { it.audioTrackType == "ORIGINAL" } }
                ?: groups.values.firstOrNull { g -> g.none { it.isAutoDubbed } }
                ?: groups.values.first()
            // Within one track group keep at most one variant per itag (prefer first).
            return preferred.distinctBy { it.itag }
        }
        private const val MIN_CACHE_TTL_MS = 60_000L
        private const val DEFAULT_CACHE_TTL_MS = 4 * 60 * 60_000L
        private const val MAX_CACHE_TTL_MS = 5 * 60 * 60_000L
        private const val MAX_CACHED_VIDEOS = 256
    }
}
