// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.Part
import retrofit2.http.POST
import retrofit2.http.PATCH
import retrofit2.http.Url
import retrofit2.Response

/**
 * Audiobookshelf endpoints. Every call takes an absolute @Url because the base
 * URL is user-entered at runtime (Retrofit's static baseUrl is a placeholder).
 * Verified routes from server/routers/ApiRouter.js on 2026-12-06.
 */
interface AbsApi {

    @POST
    suspend fun login(@Url url: String, @Body body: AbsLoginRequest): Response<ResponseBody>

    @GET
    suspend fun libraries(@Url url: String): AbsLibrariesResponse

    @GET
    suspend fun items(@Url url: String): AbsItemsResponse

    @GET
    suspend fun search(@Url url: String): AbsSearchResponse

    @GET
    suspend fun item(@Url url: String): AbsItem

    /** Server-computed personalized shelves (Home reuse, plan Task 10.7). */
    @GET
    suspend fun personalized(@Url url: String): List<AbsShelf>

    @GET
    suspend fun series(@Url url: String): AbsSeriesListResponse

    @GET
    suspend fun filterData(@Url url: String): AbsFilterData

    @GET
    suspend fun itemsInProgress(@Url url: String): AbsItemsInProgress

    @GET
    suspend fun progressAll(@Url url: String): List<AbsProgress>

    /** F3.7: ONE item's progress record (the recorded progress_get.json shape). */
    @GET
    suspend fun progress(@Url url: String): AbsProgress

    /**
     * Single-item progress write: `PATCH /api/me/progress/:id` (ABS
     * `MeController.updateMediaProgress`, res.sendStatus(200) answers plain
     * text `"OK"`). Takes a FLAT JSON object (`currentTime` seconds, optional
     * `duration` seconds) — never the `{"mediaProgress":[...]}` batch wrapper,
     * which ABS answers `400 'Missing request payload'`.
     */
    @PATCH
    suspend fun updateMediaProgress(@Url url: String, @Body body: RequestBody): Response<ResponseBody>

    /**
     * D3 (F4.8 prerequisite): the server reads a raw array as `400 Bad Request`;
     * the chapters must ride in an object body `{"chapters":[...]}` (recorded
     * live in `app/src/test/fixtures/abs/live/chapters_*.json`).
     */
    @POST
    suspend fun postChapters(@Url url: String, @Body body: AbsChaptersBody): Response<ResponseBody>

    @GET
    suspend fun downloadItem(@Url url: String): Response<ResponseBody>

    /** Audio bookmarks are keyed by their numeric time, not by a separate id. */
    @GET
    suspend fun bookmarks(@Url url: String): List<AbsBookmark>

    @POST
    suspend fun createBookmark(@Url url: String, @Body body: RequestBody): Response<ResponseBody>

    @PATCH
    suspend fun updateBookmark(@Url url: String, @Body body: RequestBody): Response<ResponseBody>

    @DELETE
    suspend fun deleteBookmark(@Url url: String): Response<ResponseBody>

    @Multipart
    @POST
    suspend fun upload(
        @Url url: String,
        @Part parts: List<MultipartBody.Part>,
    ): Response<ResponseBody>
}