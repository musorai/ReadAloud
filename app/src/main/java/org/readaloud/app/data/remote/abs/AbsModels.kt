package org.readaloud.app.data.remote.abs

import kotlinx.serialization.Serializable

// DTOs mirroring the Audiobookshelf API (verified against api.audiobookshelf.org
// and server/routers/ApiRouter.js on 2026-12-06). Unknown keys are ignored by the
// shared Json config; defaults keep partial payloads parseable.

@Serializable
data class AbsLoginRequest(val username: String, val password: String)

@Serializable
data class AbsUser(val token: String? = null, val username: String? = null)

@Serializable
data class AbsLoginResponse(val user: AbsUser? = null)

@Serializable
data class AbsFolder(val id: String = "", val fullPath: String? = null)

@Serializable
data class AbsLibrary(val id: String = "", val name: String? = null, val folders: List<AbsFolder> = emptyList())

@Serializable
data class AbsLibrariesResponse(val libraries: List<AbsLibrary> = emptyList())

@Serializable
data class AbsFileMeta(val filename: String? = null, val ext: String? = null, val path: String? = null)

@Serializable
data class AbsAudioFile(val metadata: AbsFileMeta? = null)

@Serializable
data class AbsTrackMeta(val title: String? = null)

@Serializable
data class AbsTrack(
    val ino: Long = 0,
    val index: Int = 0,
    val metadata: AbsTrackMeta? = null,
    val audioFile: AbsAudioFile? = null,
)

@Serializable
data class AbsMetadata(
    val title: String? = null,
    val subtitle: String? = null,
    val authorName: String? = null,
    val seriesName: String? = null,
    val genres: List<String>? = null,
    val publishedYear: String? = null,
)

@Serializable
data class AbsMedia(val metadata: AbsMetadata? = null, val tracks: List<AbsTrack>? = null)

@Serializable
data class AbsItem(
    val id: String = "",
    val libraryId: String? = null,
    val addedAt: Long? = null,
    val media: AbsMedia? = null,
    // Some endpoints return minified metadata under mediaMetadata instead of media.metadata
    val mediaMetadata: AbsMetadata? = null,
)

@Serializable
data class AbsItemsResponse(
    val results: List<AbsItem> = emptyList(),
    val total: Int = 0,
    val limit: Int = 0,
    val page: Int = 0,
)

/** One search hit: the server wraps each library item under a `libraryItem` key. */
@Serializable
data class AbsSearchBookHit(val libraryItem: AbsItem = AbsItem())

/**
 * The `/api/libraries/:id/search` envelope. The server returns entity-grouped
 * results: `book` hits (each wrapping a libraryItem) plus narrators/genres/series/
 * authors/tags groups. Only `book` is parsed here (the v0.0.13 defect fix); the
 * group fields are ignored by the shared Json (ignoreUnknownKeys) until entity
 * search needs them. Verified against ABS v2.38.0 on 2026-12-06: the top-level
 * keys are book/narrators/tags/genres/series/authors, with no `results` key.
 */
@Serializable
data class AbsSearchResponse(
    val book: List<AbsSearchBookHit> = emptyList(),
)

@Serializable
data class AbsProgress(
    val libraryItemId: String = "",
    val episodeId: String? = null,
    val currentTime: Double = 0.0,
    val duration: Double = 0.0,
    val isFinished: Boolean = false,
)

@Serializable
data class AbsProgressUpdate(
    val libraryItemId: String,
    val currentTime: Double,
    val duration: Double,
)

@Serializable
data class AbsProgressBatch(val mediaProgress: List<AbsProgressUpdate> = emptyList())

/** Connection states surfaced in Settings and the browse banner. */
enum class AbsConnectionStatus { DISCONNECTED, CONNECTING, CONNECTED, UNAUTHORIZED, UNREACHABLE }

data class AbsConnectionState(
    val status: AbsConnectionStatus = AbsConnectionStatus.DISCONNECTED,
    val libraries: List<AbsLibrary> = emptyList(),
)