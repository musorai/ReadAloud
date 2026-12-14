package org.readaloud.app.data.remote.audible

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
 * `num_results` 5-50, `response_groups=product_attrs,contributors,media,rating`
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

        val response = client.newCall(Request.Builder().url(url).get().build()).execute()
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
    ): AudibleSearchResponseDto = withContext(Dispatchers.IO) {
        val base = (testBaseUrl ?: hostFor(storefront)).toHttpUrl()
        val url = base.newBuilder()
            .addPathSegments("1.0/catalog/products")
            .addQueryParameter("num_results", numResults.toString())
            .addQueryParameter("products_sort_by", sortBy)
            .addQueryParameter("response_groups", RESPONSE_GROUPS)
            .build()

        val response = client.newCall(Request.Builder().url(url).get().build()).execute()
        response.use {
            val body = it.body?.string()
                ?: throw IllegalStateException("Audible catalog returned an empty body")
            if (!it.isSuccessful) {
                throw AudibleCatalogHttpException("Audible catalog HTTP ${it.code}", it.code)
            }
            json.decodeFromString(AudibleSearchResponseDto.serializer(), body)
        }
    }

    class AudibleCatalogHttpException(message: String, val code: Int) : Exception(message)

    private companion object {
        const val RESPONSE_GROUPS = "product_attrs,contributors,media,rating"
    }
}
