// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.audible

import org.readaloud.app.util.await
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.readaloud.app.data.remote.audible.dto.AudibleSearchResponseDto

/**
 * The Audible anonymous catalog API (discovery design section 8; capability
 * matrix AUDIBLE rows). Structurally cookie-free: NO_COOKIES stores and sends
 * nothing, there is no credential surface at all, and nothing is ever posted.
 *
 * Verified live (2026-12-13): keyword search with `page` continuation,
 * `num_results` 5-50, `response_groups=product_attrs,contributors,media,rating,series`
 * (authors, narrators, images, ratings with vote counts), region hosts
 * api.audible.{com,co.uk}. The German/French hosts follow the same pattern but
 * launch scope is US/GB, so only those two are mapped.
 */
class AudibleApi(private val json: Json) {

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

    /** Region host per storefront, verified in the capability matrix. */
    fun hostFor(storefront: String): String = when (storefront) {
        "GB" -> "https://api.audible.co.uk"
        else -> "https://api.audible.com"
    }

    suspend fun search(
        query: String,
        storefront: String,
        page: Int,
        numResults: Int,
    ): AudibleSearchResponseDto = withContext(Dispatchers.IO) {
        val base = (testBaseUrl ?: hostFor(storefront)).toHttpUrl()
        val url = base.newBuilder()
            .addPathSegments("1.0/catalog/products")
            .addQueryParameter("keywords", query)
            .addQueryParameter("num_results", numResults.toString())
            .addQueryParameter("page", page.toString())
            .addQueryParameter("response_groups", RESPONSE_GROUPS)
            .build()

        val response = client.newCall(Request.Builder().url(url).get().build()).await()
        response.use {
            val body = it.body?.string()
                ?: throw IllegalStateException("Audible catalog returned an empty body")
            if (!it.isSuccessful) {
                throw AudibleCatalogHttpException("Audible catalog HTTP ${it.code}", it.code)
            }
            json.decodeFromString(AudibleSearchResponseDto.serializer(), body)
        }
    }

    /**
     * One chart page of the SAME anonymous catalog endpoint, query-less:
     * `products_sort_by` selects the provider's own published ordering.
     * Both values verified live 2026-12-14 (US + GB hosts, 200 with the
     * app's response groups; stable order across repeated runs):
     * `BestSellers` (bestseller-sorted listing) and `AvgRating`
     * (top-rated listing). No user query is sent — there is nothing to.
     */
    suspend fun chart(
        storefront: String,
        sortBy: String,
        numResults: Int,
        categoryId: String? = null,
    ): AudibleSearchResponseDto = withContext(Dispatchers.IO) {
        val base = (testBaseUrl ?: hostFor(storefront)).toHttpUrl()
        val builder = base.newBuilder()
            .addPathSegments("1.0/catalog/products")
            .addQueryParameter("num_results", numResults.toString())
            .addQueryParameter("products_sort_by", sortBy)
            .addQueryParameter("response_groups", RESPONSE_GROUPS)
        if (!categoryId.isNullOrBlank()) builder.addQueryParameter("category_id", categoryId)
        val url = builder.build()

        val response = client.newCall(Request.Builder().url(url).get().build()).await()
        response.use {
            val body = it.body?.string()
                ?: throw IllegalStateException("Audible catalog returned an empty body")
            if (!it.isSuccessful) {
                throw AudibleCatalogHttpException("Audible catalog HTTP ${it.code}", it.code)
            }
            json.decodeFromString(AudibleSearchResponseDto.serializer(), body)
        }
    }

    /** Anonymous batch product lookup by ASIN (max 25 per call, one HTTP request). */
    suspend fun lookupByAsins(storefront: String, asins: List<String>): List<org.readaloud.app.data.remote.audible.dto.AudibleProductDto> = withContext(Dispatchers.IO) {
        val clean = asins.map { it.trim() }.filter { it.matches(Regex("[A-Z0-9]{10}")) }.distinct().take(25)
        if (clean.isEmpty()) return@withContext emptyList()
        val base = (testBaseUrl ?: hostFor(storefront)).toHttpUrl()
        val url = base.newBuilder()
            .addPathSegments("1.0/catalog/products")
            .addQueryParameter("asins", clean.joinToString(","))
            .addQueryParameter("num_results", "25")
            .addQueryParameter("response_groups", RESPONSE_GROUPS)
            .build()
        val response = client.newCall(Request.Builder().url(url).get().build()).await()
        response.use {
            val body = it.body?.string() ?: throw IllegalStateException("Audible catalog returned an empty body")
            if (!it.isSuccessful) throw AudibleCatalogHttpException("Audible catalog HTTP ${it.code}", it.code)
            json.decodeFromString(AudibleSearchResponseDto.serializer(), body).products
        }
    }

    /** Use the provider's child ASINs. A title search cannot establish membership. */
    internal suspend fun seriesPage(storefront: String, id: String, requested: Int?, origin: String?) = withContext(Dispatchers.IO) {
        require(id.matches(Regex("[A-Z0-9]{10}")) && (requested == null || requested in 0..100))
        val base = (testBaseUrl ?: hostFor(storefront)).toHttpUrl()
        suspend fun read(url: okhttp3.HttpUrl) =
            client.newCall(Request.Builder().url(url).build()).await().use {
                if (!it.isSuccessful) throw AudibleCatalogHttpException("Series unavailable", it.code)
                checkNotNull(it.body).string()
            }
        val root = base.newBuilder().addPathSegments("1.0/catalog/products").build()
        val detail = root.newBuilder().addPathSegment(id).addQueryParameter("response_groups", "relationships").build()
        val series = json.decodeFromString<org.readaloud.app.data.remote.audible.dto.AudibleSeriesResponse>(read(detail)).product
        require(series.asin == id)
        val ids = series.relationships.filter { it.direction == "child" && it.type == "series" }
            .sortedBy { it.sort?.toDoubleOrNull() ?: Double.MAX_VALUE }
            .mapNotNull { it.asin?.takeIf { asin -> asin.matches(Regex("[A-Z0-9]{10}")) } }.distinct()
        val page = requested ?: (ids.indexOf(origin).coerceAtLeast(0) / 25)
        val selected = ids.drop(page * 25).take(25)
        val products = if (selected.isEmpty()) emptyList() else {
            val lookup = root.newBuilder().addQueryParameter("asins", selected.joinToString(","))
                .addQueryParameter("num_results", "25").addQueryParameter("response_groups", RESPONSE_GROUPS).build()
            val byId = json.decodeFromString<AudibleSearchResponseDto>(read(lookup)).products.associateBy { it.asin }
            selected.mapNotNull { byId[it] }.filter { dto -> dto.series.orEmpty().any { it.asin == id } }
        }
        Triple(products, page, ids.size > (page + 1) * 25)
    }

    class AudibleCatalogHttpException(message: String, val code: Int) : Exception(message)

    private companion object {
        const val RESPONSE_GROUPS = "product_attrs,contributors,media,rating,series,category_ladders"
    }
}
