// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
class LibroFmApi(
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

    /** Test-only base override (the instrumented E2E points the API at the
     *  MockWebServer; internal = same-module test source sets). */
    internal fun useTestBaseUrl(url: String) {
        baseUrl = url
    }

    /**
     * Explore search. [page] is the 1-BASED API page (the repository converts
     * its zero-based query page; the server clamps 0 to the first page - L0).
     * Observed page size 24; `total_pages` drives exhaustion.
     */
    suspend fun search(query: String, page: Int, bearerToken: String? = null): LibroFmSearchResponse {
        val url = "$baseUrl/api/v10/explore/search" +
            "?q=" + java.net.URLEncoder.encode(query, "UTF-8") + "&page=$page"
        return json.decodeFromString(httpClient.get(url, bearerToken = bearerToken))
    }

    /**
     * Full details for an ISBN. REQUIRES the `X-LibroFm-AppVer` header
     * (verified 404 without it - L0), which [LibroFmHttpClient] always sends.
     * With a bearer, catalog payloads answer for the signed-in account.
     */
    suspend fun audiobookDetails(isbn: String, bearerToken: String? = null): LibroFmDetailsResponse =
        json.decodeFromString(httpClient.get("$baseUrl/api/v10/explore/audiobook_details/$isbn", bearerToken = bearerToken))

    /** The owned library (401 anonymous - the entitlement boundary, L0.4). */
    suspend fun library(page: Int, bearerToken: String): String =
        httpClient.get("$baseUrl/api/v10/library?page=$page", bearerToken = bearerToken)

    /**
     * The download manifest for an OWNED book (401 anonymous): `parts[]`
     * (signed CDN URLs, ~45-min TTL) + `tracks[]` (number, chapter_title,
     * length_msec/length_sec - L0.4). Raw string: the worker/owned surface
     * parses its own DTOs.
     */
    suspend fun downloadManifest(isbn: String, bearerToken: String): String =
        httpClient.get("$baseUrl/api/v10/download-manifest?isbn=$isbn", bearerToken = bearerToken)

    /** A curated browse collection (design 8: new-releases source, deferred). */
    suspend fun playlist(id: Long): LibroFmSearchResponse {
        // The playlist endpoint returns the same audiobook_collection envelope
        // (L0 fixture playlist_1309_full_cast.json).
        return json.decodeFromString(httpClient.get("$baseUrl/api/v10/explore/playlists/$id"))
    }
}
