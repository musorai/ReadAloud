package org.readaloud.app.data.remote.librofm

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import org.readaloud.app.data.remote.librofm.dto.LibroFmDetailsResponse
import org.readaloud.app.data.remote.librofm.dto.LibroFmSearchResponse

/**
 * Typed libro.fm API calls (LIBROFM provider design 5; plan L1.4). Transport
 * lives in [LibroFmHttpClient] (headers, scoping, retries, exceptions);
 * this class pins the paths and decodes. Malformed bodies raise
 * [LibroFmHttpClient.LibroFmUnavailableException] (the unavailability
 * ladder) - a parse failure is never a crash and never cached as empty.
 *
 * The bearer arrives in L2 (auth); every call accepts it transparently so
 * the owned surface (L2.4) needs no transport change.
 */
@Singleton
class LibroFmApi @Inject constructor(
    private val httpClient: LibroFmHttpClient,
    private val json: Json,
) {
    internal constructor(
        baseUrl: String,
        httpClient: LibroFmHttpClient,
        json: Json,
    ) : this(httpClient, json) {
        this.baseUrl = baseUrl
    }

    /** API base: all endpoints live on the app host itself (L0 - no separate
     *  API host; covers/samples/CDN are separate hosts served by their own
     *  URLs straight to Coil/the player, never through this client). */
    var baseUrl: String = "https://libro.fm"
        private set

    /**
     * Explore search. [page] is the 1-BASED API page (the repository converts
     * its zero-based query page; the server clamps 0 to the first page - L0).
     * Observed page size 24; `total_pages` drives exhaustion.
     */
    suspend fun search(query: String, page: Int): LibroFmSearchResponse {
        val url = "$baseUrl/api/v10/explore/search" +
            "?q=" + java.net.URLEncoder.encode(query, "UTF-8") + "&page=$page"
        return json.decodeFromString(httpClient.get(url))
    }

    /**
     * Full details for an ISBN. REQUIRES the `X-LibroFm-AppVer` header
     * (verified 404 without it - L0), which [LibroFmHttpClient] always sends.
     */
    suspend fun audiobookDetails(isbn: String): LibroFmDetailsResponse =
        json.decodeFromString(httpClient.get("$baseUrl/api/v10/explore/audiobook_details/$isbn"))

    /** A curated browse collection (design 8: new-releases source, deferred). */
    suspend fun playlist(id: Long): LibroFmSearchResponse {
        // The playlist endpoint returns the same audiobook_collection envelope
        // (L0 fixture playlist_1309_full_cast.json).
        return json.decodeFromString(httpClient.get("$baseUrl/api/v10/explore/playlists/$id"))
    }
}
