// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.applebooks

import org.readaloud.app.util.await
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.readaloud.app.data.remote.applebooks.dto.AppleSearchResponseDto

/**
 * The Apple Books audiobook search API (documented public iTunes Search API;
 * capability matrix APPLE BOOKS rows). Structurally cookie-free, no auth, no
 * POSTs. Live-verified 2026-12-13 on US and GB storefronts with `limit` +
 * `offset` continuation; the RU storefront returns zero audiobook results
 * (verified) and is never queried.
 */
class AppleBooksApi(private val json: Json) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Test hook: route every storefront through one MockWebServer URL. */
    internal var testBaseUrl: String? = null
    internal fun useTestBaseUrl(url: String) {
        testBaseUrl = url
    }

    suspend fun search(
        query: String,
        storefront: String,
        page: Int,
        limit: Int,
    ): AppleSearchResponseDto = withContext(Dispatchers.IO) {
        val base = (testBaseUrl ?: "https://itunes.apple.com").toHttpUrl()
        val url = base.newBuilder()
            .addPathSegments("search")
            .addQueryParameter("term", query)
            .addQueryParameter("media", "audiobook")
            .addQueryParameter("entity", "audiobook")
            .addQueryParameter("country", storefront)
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("offset", (page * limit).toString())
            .build()

        val response = client.newCall(Request.Builder().url(url).get().build()).await()
        response.use {
            val body = it.body?.string()
                ?: throw IllegalStateException("Apple Books returned an empty body")
            if (!it.isSuccessful) {
                throw AppleBooksHttpException("Apple Books HTTP ${it.code}", it.code)
            }
            json.decodeFromString(AppleSearchResponseDto.serializer(), body)
        }
    }

    class AppleBooksHttpException(message: String, val code: Int) : Exception(message)
}
