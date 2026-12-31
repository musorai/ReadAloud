// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.util.await
import org.readaloud.app.util.catching

fun interface PublicRatingFeeds {
    suspend fun fetch(provider: ExternalProviderId, market: String): List<ExternalListing>
}

/** Fixed public lists only. Never send a user's titles, history, search or account to either site. */
class WebsiteRatingFeeds @Inject constructor(base: OkHttpClient) : PublicRatingFeeds {
    private val client = base.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false).callTimeout(15, TimeUnit.SECONDS).build()

    override suspend fun fetch(provider: ExternalProviderId, market: String): List<ExternalListing> =
        withContext(Dispatchers.IO) {
            require(market == "GB" || market == "US")
            val url = when (provider) {
                ExternalProviderId.APPLE_BOOKS -> "https://books.apple.com/${market.lowercase()}/charts/audiobooks"
                ExternalProviderId.GOODREADS -> "https://www.goodreads.com/list/show/426.Best_Audiobooks"
                ExternalProviderId.AUDIBLE -> return@withContext emptyList()
            }
            client.newCall(Request.Builder().url(url).build()).await().use { response ->
                check(response.isSuccessful)
                val source = checkNotNull(response.body).source()
                check(!source.request(4L * 1024 * 1024))
                val html = source.readUtf8()
                if (provider == ExternalProviderId.APPLE_BOOKS) apple(html, market) else goodreads(html)
            }
        }

    internal companion object {
        // The public Apple Books chart embeds the audiobook data used to render its cards.
        // This is separate from iTunes keyword search, which omits customer ratings.
        fun apple(html: String, market: String): List<ExternalListing> {
            val country = market.lowercase()
            val script = Jsoup.parse(html).selectFirst("script[id^=shoebox-$country-isAudiobook-true-limit-]")
                ?: return emptyList()
            val rows = Json.parseToJsonElement(script.data()).jsonObject["chartsList"]?.jsonObject
                ?.get("data")?.jsonArray ?: return emptyList()
            return rows.mapNotNull { element ->
                catching {
                    val row = element.jsonObject
                    require(row["type"]?.jsonPrimitive?.content == "audio-books")
                    val id = row.getValue("id").jsonPrimitive.content
                    val data = row.getValue("attributes").jsonObject
                    val link = data.getValue("url").jsonPrimitive.content.toHttpUrlOrNull()!!
                    require(link.isHttps && link.host == "books.apple.com" &&
                        link.encodedPath.startsWith("/$country/audiobook/") && link.pathSegments.last() == "id$id")
                    val score = data.getValue("userRating").jsonObject
                    val rating = AttributedRating("Apple Books", score.getValue("value").jsonPrimitive.doubleOrNull!!,
                        5.0, score.getValue("ratingCount").jsonPrimitive.intOrNull!!, RatingScope.RECORDING)
                    val title = data.getValue("name").jsonPrimitive.contentOrNull.orEmpty().trim()
                    require(title.isNotEmpty() && rating.isPublished())
                    val art = data["artwork"]?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
                        ?.replace("{w}", "400")?.replace("{h}", "400")?.replace("{f}", "jpg")
                    ExternalListing(ExternalProviderId.APPLE_BOOKS, market, id, title,
                        data["artistName"]?.jsonPrimitive?.contentOrNull, data["narrator"]?.jsonPrimitive?.contentOrNull,
                        art?.takeIf { it.startsWith("https://") }, link.toString(), null, null, rating,
                        data["language"]?.jsonPrimitive?.contentOrNull,
                        genres = data["genreNames"]?.jsonArray.orEmpty()
                            .mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
                            .distinct(),
                    )
                }.getOrNull()
            }
        }

        private val bookPath = Regex("""/book/show/(\d+)(?:[.-][^/?#]*)?""")
        private val summary = Regex("""([0-5](?:\.\d+)?) avg rating\s*[—–-]\s*([\d,]+) ratings?\b""")

        // Listopia votes rank the list itself. Only the separate book average and
        // its rating count qualify. Goodreads does not identify a specific narration.
        fun goodreads(html: String): List<ExternalListing> =
            Jsoup.parse(html).select("tr").mapNotNull { row ->
                val anchor = row.selectFirst("a.bookTitle") ?: return@mapNotNull null
                val path = anchor.attr("href")
                val id = bookPath.matchEntire(path)?.groupValues?.get(1) ?: return@mapNotNull null
                val title = anchor.text().trim().ifBlank { return@mapNotNull null }
                val text = row.selectFirst(".minirating")?.text() ?: return@mapNotNull null
                val (_, score, count) = summary.find(text)?.groupValues ?: return@mapNotNull null
                val rating = AttributedRating("Goodreads", score.toDouble(), 5.0,
                    count.replace(",", "").toIntOrNull() ?: return@mapNotNull null, RatingScope.WORK)
                if (!rating.isPublished()) return@mapNotNull null
                // Listopia embeds 50px or 75px thumbnails. Request the same cover at display size.
                val art = row.selectFirst("img.bookCover")?.attr("src")?.let { url ->
                    when {
                        !url.startsWith("https://i.gr-assets.com/") -> url
                        url.endsWith("._SY75_.jpg") -> url.removeSuffix("._SY75_.jpg") + "._SY600_.jpg"
                        url.endsWith("._SX50_.jpg") -> url.removeSuffix("._SX50_.jpg") + "._SY600_.jpg"
                        else -> url
                    }
                }
                ExternalListing(ExternalProviderId.GOODREADS, "GLOBAL", id, title,
                    row.selectFirst("a.authorName")?.text(), null, art?.takeIf { it.startsWith("https://") },
                    "https://www.goodreads.com/book/show/$id", null, null, rating, null)
            }
    }
}
