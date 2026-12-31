// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librivox

import org.readaloud.app.data.remote.librivox.dto.LibriVoxFeed
import retrofit2.http.GET
import retrofit2.http.Query

/**
 * LibriVox audiobooks API. Base URL: https://librivox.org/api/feed/
 *
 * Search semantics (verified live 2026-12-05, see IMPLEMENTATION_PLAN.md Phase 2):
 * - [title] supports anchored prefix search: pass "^query" to match titles starting
 *   with the query (case-insensitive). Retrofit URL-encodes the caret to %5E.
 * - [author] works the same way.
 * - [genre] is partially broken server-side (500 for some values); callers must use
 *   the verified genre set (Drama, Romance, Science, Poetry, History, Comedy,
 *   Literary Fiction, Biography).
 * - Unknown parameters (like the nonexistent "any") are silently ignored.
 * - No results: HTTP 404 with body {"error":"Audiobooks could not be found"}.
 *   Retrofit surfaces this as HttpException.NotFound; the repository treats 404 as
 *   an empty result.
 */
interface LibriVoxApi {

    @GET("audiobooks/")
    suspend fun getBooks(
        @Query("title") title: String? = null,
        @Query("author") author: String? = null,
        @Query("genre") genre: String? = null,
        @Query("id") id: String? = null,
        @Query("format") format: String = "json",
        @Query("extended") extended: Int = 1,
        @Query("coverart") coverart: Int = 1,
        @Query("limit") limit: Int = 20,
        @Query("offset") offset: Int = 0,
        @Query("sort_order") sortOrder: String? = null,
    ): LibriVoxFeed
}