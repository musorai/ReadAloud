package org.readaloud.app.data.remote.abs

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.add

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

/** Audio-file metadata; `title` only appears on some track shapes (edited track names). */
@Serializable
data class AbsFileMeta(
    val filename: String? = null,
    val ext: String? = null,
    val path: String? = null,
    val size: Long? = null,
    val title: String? = null,
)

/**
 * One entry of `media.audioFiles` (present in default AND expanded item
 * responses; recorded live in `app/src/test/fixtures/abs/live/
 * item_*_default.json`). When the expanded response is unavailable these
 * files are the fallback chapter source (C6): `index` is 1-based, `ino` is
 * the file inode VERBATIM as the server sends it — a STRING that on
 * NFS/SMB/Windows volumes can exceed 64 bits or be non-numeric, so it is
 * never parsed into a number (A4). `exclude`/`invalid` mark files the
 * scanner keeps in the list but must not become chapters (A5).
 */
@Serializable
data class AbsAudioFile(
    val index: Int = 0,
    val ino: String = "",
    val duration: Double? = null,
    val codec: String? = null,
    val mimeType: String? = null,
    val exclude: Boolean? = null,
    val invalid: Boolean? = null,
    val metadata: AbsFileMeta? = null,
)

/**
 * One entry of `media.tracks` — only present WITH `?expanded=1` (C6, live
 * fixtures `item_*_expanded.json`). `index` is 1-based and ordered;
 * `startOffset`/`duration` are seconds (F3.7's progress coordinates read
 * them); `contentUrl` is hostless (`/api/items/:id/file/<ino>`); `ino` is
 * kept VERBATIM as the server's STRING (A4): on NFS/SMB/Windows volumes
 * inodes can exceed 64 bits or be non-numeric, and one unparseable file must
 * not fail the whole item; `metadata` is the file metadata (`filename`,
 * `ext`, ...). Old server shapes nested an `audioFile` instead.
 */
@Serializable
data class AbsTrack(
    val index: Int = 0,
    val ino: String = "",
    val title: String? = null,
    val duration: Double? = null,
    val startOffset: Double? = null,
    val contentUrl: String? = null,
    val mimeType: String? = null,
    val codec: String? = null,
    val metadata: AbsFileMeta? = null,
    val audioFile: AbsAudioFile? = null,
)

/**
 * One entry of `media.chapters` (present with AND without `?expanded=1`;
 * `start`/`end` are seconds, `id` is the chapter position). Kept for the
 * playback/progress work (F3.7); not yet mapped into the chapter list.
 */
@Serializable
data class AbsChapter(
    val id: Int? = null,
    val start: Double? = null,
    val end: Double? = null,
    val title: String? = null,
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

/**
 * `media.metadata.series` arrives in TWO shapes (recorded live, ABS 2.38.0):
 * an array of links in item details, and a SINGLE old-format object in the
 * series-filtered items response (`filter_series_*_b64.json`). Coerce the
 * object into a one-element list so both parse into the same model.
 */
object AbsSeriesLinksSerializer :
    JsonTransformingSerializer<List<AbsSeriesLink>?>(ListSerializer(AbsSeriesLink.serializer()).nullable) {
    override fun transformDeserialize(element: JsonElement): JsonElement = when (element) {
        is JsonArray -> element
        is JsonObject -> buildJsonArray { add(element) }
        else -> buildJsonArray { }
    }
}

/** One author ref as it appears in expanded metadata `authors[]` (A3). */
@Serializable
data class AbsAuthorRef(val id: String? = null, val name: String? = null)

@Serializable
data class AbsMetadata(
    val title: String? = null,
    val subtitle: String? = null,
    /** Comma-joined display form ("A, B") — per-author names live in [authors]. */
    val authorName: String? = null,
    val seriesName: String? = null,
    val genres: List<String>? = null,
    val publishedYear: String? = null,
    /** Series memberships (verified against ABS v2.38.0 media metadata). */
    @Serializable(with = AbsSeriesLinksSerializer::class)
    val series: List<AbsSeriesLink>? = null,
    /** Raw language code, e.g. "eng" (ISO 639-2 on ABS book metadata). */
    val language: String? = null,
    val narrators: List<String>? = null,
    /** Per-author list (A3): the reliable form for multi-author matching. */
    val authors: List<AbsAuthorRef>? = null,
)

@Serializable
data class AbsMedia(
    val metadata: AbsMetadata? = null,
    val tracks: List<AbsTrack>? = null,
    val audioFiles: List<AbsAudioFile>? = null,
    val chapters: List<AbsChapter>? = null,
)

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
    /** Epoch ms (recorded live in progress_get.json) — DESIGN's merge stamp. */
    val lastUpdate: Long? = null,
)

@Serializable
data class AbsProgressUpdate(
    val libraryItemId: String,
    val currentTime: Double,
    /**
     * MINOR-4: the BOOK duration when known; null = unknown. The payload is
     * serialized with `explicitNulls = false` (AbsClient.reportProgress), so
     * an unknown duration is OMITTED and never overwrites the server's stored
     * duration with 0.
     */
    val duration: Double? = null,
)

@Serializable
data class AbsProgressBatch(val mediaProgress: List<AbsProgressUpdate> = emptyList())

/**
 * One chapter of the D3 body: `start`/`end` in SECONDS (live fixture shape).
 * `title` must be a NON-EMPTY string — the server rejects the whole batch
 * (400) when any title is null/empty/non-string — so [AbsClient.postChapters]
 * substitutes a "Chapter N" fallback for blank titles (A2).
 */
@Serializable
data class AbsChapterUpload(
    val index: Int,
    val start: Double,
    val end: Double,
    val title: String = "",
)

/**
 * D3: `POST /api/items/:id/chapters` takes `{"chapters":[...]}`, NOT a raw
 * array. The server IGNORES `index` — the array POSITION is the stored chapter
 * id — so the list must arrive in final order (A2).
 */
@Serializable
data class AbsChaptersBody(val chapters: List<AbsChapterUpload> = emptyList())

/** D3 success body: `{"success": true, "updated": true}` (live fixture). */
@Serializable
data class AbsChaptersResult(val success: Boolean? = null, val updated: Boolean? = null)

/**
 * Outcome of the pre-upload "already on your server" lookup (F4.8, A1). The
 * INCONCLUSIVE arm is distinct on purpose: a duplicate upload answers 200 and
 * APPENDS files to the existing item, so when the lookup cannot decide, the
 * copy worker must REFUSE to upload instead of risking a duplicate.
 */
sealed interface AbsTitleAuthorLookup {
    /** The library already holds this title/author; do not upload again. */
    data class Found(val item: AbsItem) : AbsTitleAuthorLookup

    /** Definitively not on the server (the search window decided). */
    data object NotFound : AbsTitleAuthorLookup

    /** The search result window was full even after one wider retry: cannot decide. */
    data object Inconclusive : AbsTitleAuthorLookup
}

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

/**
 * One-shot failure of the LAST connect attempt (re-check MAJOR-1): the
 * sign-in-again form must show WHY the attempt failed — before the fix a
 * wrong password or an unreachable server left the previous status (and its
 * "session expired" text) untouched, failing silently.
 */
enum class AbsConnectFailure { BAD_CREDENTIALS, UNREACHABLE }

data class AbsConnectionState(
    val status: AbsConnectionStatus = AbsConnectionStatus.DISCONNECTED,
    val libraries: List<AbsLibrary> = emptyList(),
    /** Set on a failed connect, cleared by the next attempt and on success. */
    val lastConnectFailure: AbsConnectFailure? = null,
)