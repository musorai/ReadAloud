// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.internetarchive

import org.readaloud.app.data.remote.internetarchive.dto.IAMetadataResponse
import org.readaloud.app.data.remote.internetarchive.dto.IASearchResponse
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Internet Archive public APIs (no auth). Base URL https://archive.org/.
 *
 * - advancedsearch.php: catalogue search. `page` is 1-based here (the app's
 *   SearchQuery.page is 0-based; the repository converts). `fl[]`/`sort[]` are
 *   repeatable params.
 * - metadata/{identifier}: item metadata + file listing.
 *
 * Verified live 2026-12-06. IA asks clients to send a descriptive User-Agent and
 * honour 429/Retry-After; the shared OkHttp stack sets a User-Agent and the
 * RetryInterceptor backs off on 429/5xx.
 */
interface InternetArchiveApi {

    @GET("advancedsearch.php")
    suspend fun advancedSearch(
        @Query("q") query: String,
        @Query("fl[]") fields: List<String>,
        @Query("rows") rows: Int,
        @Query("page") page: Int,
        @Query("sort[]") sort: List<String> = emptyList(),
        @Query("output") output: String = "json",
    ): IASearchResponse

    @GET("metadata/{identifier}")
    suspend fun metadata(@Path("identifier") identifier: String): IAMetadataResponse
}