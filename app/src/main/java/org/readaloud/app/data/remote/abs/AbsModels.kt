package org.readaloud.app.data.remote.abs

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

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

/**
 * A book's series membership as it appears in media metadata:
 * `series: [{id, name, sequence}]`. `sequence` is a string on the server and
 * may be fractional ("1.5") or empty; keep it verbatim (Phase 13 orders by
 * CAST AS FLOAT server-side, so the client never re-derives ordering).
 */
@Serializable
data class AbsSeriesLink(
    val id: String? = null,
    val name: String? = null,
    val sequence: String? = null,
)

@Serializable
data class AbsMetadata(
    val title: String? = null,
    val subtitle: String? = null,
    val authorName: String? = null,
    val seriesName: String? = null,
    val genres: List<String>? = null,
    val publishedYear: String? = null,
    /** Series memberships (verified against ABS v2.38.0 media metadata). */
    val series: List<AbsSeriesLink>? = null,
    /** Raw language code, e.g. "eng" (ISO 639-2 on ABS book metadata). */
    val language: String? = null,
    val narrators: List<String>? = null,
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
 * Narrator hit in the search envelope: `{name, numBooks}` (shape read from
 * libraryItemsBookFilters.js, ABS v2.38.0, 2026-12-06).
 */
@Serializable
data class AbsNarratorHit(val name: String = "", val numBooks: Int = 0)

/** Tag/genre hit in the search envelope: `{name, numItems}` (same source). */
@Serializable
data class AbsNameCountHit(val name: String = "", val numItems: Int = 0)

/** Old-format series object (`series.toOldJSON()`), used by series hits and the series list. */
@Serializable
data class AbsSeriesOld(
    val id: String = "",
    val name: String = "",
    val description: String? = null,
    val libraryId: String? = null,
)

/** Search series hit: `{series: {...}, books: [libraryItems]}` (same source). */
@Serializable
data class AbsSeriesSearchHit(
    val series: AbsSeriesOld = AbsSeriesOld(),
    val books: List<AbsItem> = emptyList(),
)

/** Author hit (search envelope and filterdata): old-format author + numBooks. */
@Serializable
data class AbsAuthorHit(
    val id: String = "",
    val name: String = "",
    val description: String? = null,
    val numBooks: Int = 0,
)

/**
 * The `/api/libraries/:id/search` envelope, entity-grouped. Verified against
 * ABS v2.38.0 on 2026-12-06: top-level keys are book/narrators/tags/genres/
 * series/authors, with no `results` key. Group shapes were additionally read
 * from libraryItemsBookFilters.js so empty groups still parse.
 */
@Serializable
data class AbsSearchResponse(
    val book: List<AbsSearchBookHit> = emptyList(),
    val narrators: List<AbsNarratorHit> = emptyList(),
    val tags: List<AbsNameCountHit> = emptyList(),
    val genres: List<AbsNameCountHit> = emptyList(),
    val series: List<AbsSeriesSearchHit> = emptyList(),
    val authors: List<AbsAuthorHit> = emptyList(),
)

/**
 * One server-computed personalized shelf (GET /api/libraries/:id/personalized).
 * `entities` is heterogeneous by shelf type: book-type shelves carry library
 * items, author-type shelves carry author objects. Recorded live 2026-12-06:
 * recently-added / discover / newest-authors, each `{id,label,labelStringKey,
 * type,total,entities}`.
 */
@Serializable
data class AbsShelf(
    val id: String = "",
    val label: String = "",
    val labelStringKey: String? = null,
    val type: String = "",
    val total: Int = 0,
    val entities: List<JsonElement> = emptyList(),
)

/** Series list endpoint: `GET /api/libraries/:id/series`. */
@Serializable
data class AbsSeriesListResponse(
    val results: List<AbsSeriesOld> = emptyList(),
    val total: Int = 0,
    val limit: Int = 0,
    val page: Int = 0,
)

/**
 * `GET /api/libraries/:id/filterdata`: every filter value in one call.
 * Languages are raw code strings (`data.languages.add(book.language)`,
 * libraryFilters.js line 668). The remaining groups keep heterogeneous shapes
 * across ABS versions, so they stay unparsed until a consumer needs them.
 */
@Serializable
data class AbsFilterData(
    val languages: List<String> = emptyList(),
    /** Genre strings the library actually carries (a Set on the server). */
    val genres: List<String> = emptyList(),
    val bookCount: Int = 0,
    val authorCount: Int = 0,
    val seriesCount: Int = 0,
)

/** `GET /api/me/items-in-progress` (recorded live 2026-12-06). */
@Serializable
data class AbsItemsInProgress(val libraryItems: List<AbsItem> = emptyList())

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
enum class AbsConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    UNAUTHORIZED,
    UNREACHABLE,

    /**
     * The TLS handshake against the entered https URL failed; the app waits
     * for the "Connect without encryption?" confirmation before falling back
     * to http (plan F3.3, decision D6).
     */
    NEEDS_INSECURE_CONFIRM,
}

data class AbsConnectionState(
    val status: AbsConnectionStatus = AbsConnectionStatus.DISCONNECTED,
    val libraries: List<AbsLibrary> = emptyList(),
)