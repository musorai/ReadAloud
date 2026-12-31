// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.youtube

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Stable identity and link-URL helpers for YouTube.
 *
 * [Chapter.audioUrl] never carries a raw `googlevideo.com` URL (those expire after
 * ~6h and are IP-bound). It carries a stable HTTPS link URL on `www.youtube.com`
 * under `/readaloud-link/<videoId>/<itag>` that [YouTubeHttpClient]'s media client
 * intercepts and resolves to a fresh progressive M4A URL on each open — the
 * Litres `/link` pattern.
 *
 * `itag` in a link URL is a concrete itag (`140` or `139`, pinned per detail load)
 * or `0` ("best progressive M4A", for playlist items whose formats have not been
 * resolved yet). Non-zero itags are NEVER substituted with a different itag.
 */
object YouTubeLinks {
    const val WATCH_BASE = "https://www.youtube.com/watch?v="
    const val PLAYLIST_BASE = "https://www.youtube.com/playlist?list="
    const val LINK_PREFIX = "https://www.youtube.com/readaloud-link/"
    const val LINK_PATH_PREFIX = "/readaloud-link/"

    val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    val PLAYLIST_ID_REGEX = Regex("^[A-Za-z0-9_-]{10,64}$")
    private val LINK_PATH_REGEX = Regex("^/readaloud-link/([A-Za-z0-9_-]{11})/(\\d+)$")

    /** Preferred progressive M4A itags in priority order. */
    val PREFERRED_M4A_ITAGS = listOf(140, 139)

    fun watchUrl(videoId: String): String = WATCH_BASE + videoId
    fun playlistUrl(playlistId: String): String = PLAYLIST_BASE + playlistId

    /** Stable non-expiring thumbnail URL (Coil-safe without auth). */
    fun thumbnailUrl(videoId: String): String = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    fun linkUrl(videoId: String, itag: Int, sizeBytes: Long? = null): String {
        require(VIDEO_ID_REGEX.matches(videoId)) { "Invalid YouTube videoId" }
        require(itag >= 0) { "itag must be >= 0" }
        val base = "$LINK_PREFIX$videoId/$itag"
        return if (sizeBytes != null && sizeBytes > 0) "$base?size=$sizeBytes" else base
    }

    /** Parses a link URL (any host — MockWebServer tests use a local host) by path shape. */
    fun parseLinkUrl(url: HttpUrl): YouTubeLinkRef? {
        val match = LINK_PATH_REGEX.find(url.encodedPath) ?: return null
        return YouTubeLinkRef(
            videoId = match.groupValues[1],
            itag = match.groupValues[2].toIntOrNull() ?: return null,
            expectedSizeBytes = url.queryParameter("size")?.toLongOrNull()?.takeIf { it > 0 },
        )
    }

    fun isLinkPath(encodedPath: String?): Boolean =
        encodedPath != null && encodedPath.startsWith(LINK_PATH_PREFIX)

    fun canonicalUrlForBookId(bookId: String): String? = when {
        bookId.startsWith("ytv_") -> watchUrl(bookId.removePrefix("ytv_"))
        bookId.startsWith("ytp_") -> playlistUrl(bookId.removePrefix("ytp_"))
        VIDEO_ID_REGEX.matches(bookId) -> watchUrl(bookId)
        else -> null
    }

    /** Extracts an 11-char video ID from a bare ID or common YouTube URL shapes. */
    fun extractVideoId(input: String): String? {
        val trimmed = input.trim()
        if (VIDEO_ID_REGEX.matches(trimmed)) return trimmed
        val http = parseAsHttpUrl(trimmed) ?: return null
        val host = http.host.lowercase().removePrefix("www.")
        return when {
            host == "youtu.be" -> http.pathSegments.firstOrNull()
                ?.takeIf { VIDEO_ID_REGEX.matches(it) }
            host.endsWith("youtube.com") || host == "m.youtube.com" -> {
                http.queryParameter("v")?.takeIf { VIDEO_ID_REGEX.matches(it) }
                    ?: run {
                        val first = http.pathSegments.firstOrNull()
                        val second = http.pathSegments.getOrNull(1)
                        if ((first == "shorts" || first == "live" || first == "embed") && second != null &&
                            VIDEO_ID_REGEX.matches(second)
                        ) {
                            second
                        } else {
                            null
                        }
                    }
            }
            else -> null
        }
    }

    /** Extracts a playlist ID from a bare ID or playlist/watch URL carrying `list=`. */
    fun extractPlaylistId(input: String): String? {
        val trimmed = input.trim()
        if (PLAYLIST_ID_REGEX.matches(trimmed)) return trimmed
        val http = parseAsHttpUrl(trimmed) ?: return null
        val host = http.host.lowercase().removePrefix("www.")
        if (!host.endsWith("youtube.com") && host != "youtu.be") return null
        return http.queryParameter("list")?.takeIf { PLAYLIST_ID_REGEX.matches(it) }
    }

    private fun parseAsHttpUrl(raw: String): HttpUrl? {
        val withScheme = if (raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true)
        ) {
            raw
        } else {
            "https://$raw"
        }
        return withScheme.toHttpUrlOrNull()
    }
}

data class YouTubeLinkRef(
    val videoId: String,
    val itag: Int,
    val expectedSizeBytes: Long? = null,
)
