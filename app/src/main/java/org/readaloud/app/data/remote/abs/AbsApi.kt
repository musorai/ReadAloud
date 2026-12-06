package org.readaloud.app.data.remote.abs

import okhttp3.MultipartBody
import okhttp3.ResponseBody
import okhttp3.RequestBody
import retrofit2.http.Body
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

    @GET
    suspend fun progressAll(@Url url: String): List<AbsProgress>

    @PATCH
    suspend fun progressUpdate(@Url url: String, @Body body: AbsProgressBatch): Response<ResponseBody>

    @GET
    suspend fun downloadItem(@Url url: String): Response<ResponseBody>

    @Multipart
    @POST
    suspend fun upload(
        @Url url: String,
        @Part parts: List<MultipartBody.Part>,
    ): Response<ResponseBody>
}