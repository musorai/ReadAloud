// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.knigavuhe

import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.readaloud.app.util.catching

/** One parsed search/listing card (verified against fixtures 2026-12-07). */
data class KnigavuheSearchResult(
    /** Book slug: the last path segment of /book/<slug>/ (or /paid/book/<slug>/). */
    val bookId: String,
    val url: String,
    val title: String,
    val author: String,
    val genre: String?,
    val narrator: String?,
    val seriesId: String?,
    val seriesName: String?,
    val durationMs: Long?,
    val coverUrl: String?,
    val description: String?,
    /** True when the card carries the stats blocks; intro-only and paid cards lack them in the recorded corpus. */
    val hasStatsBlock: Boolean,
    /** /paid/book/ href: the Litres-backed category, never playable here. */
    val paid: Boolean,
    /** Entity slugs for card-derived refs (K2): /author/<slug>, /reader/<slug>, /genre/<slug>. */
    val authorSlug: String? = null,
    val narratorSlug: String? = null,
    val genreSlug: String? = null,
    /** bookitem_serie_index label on series pages ("1.", "4.1."); null elsewhere. */
    val serieIndexLabel: String? = null,
)

/** One BookPlayer track (verified against fixtures 2026-12-07). */
data class KnigavuheTrack(
    val id: Long,
    val title: String,
    val url: String,
    val durationSec: Double?,
    val error: Int,
    val playerTitle: String?,
    val playerAuthors: String?,
    val playerReaders: String?,
    val playerSeries: String?,
)

/** A parsed book page: metadata, tracks and the hosted-audio verdict. */
data class KnigavuheBookPage(
    val bookId: String,
    val url: String,
    val title: String?,
    val author: String?,
    val genre: String?,
    val description: String?,
    val coverUrl: String?,
    val seriesId: String?,
    val seriesName: String?,
    /** Catalogue addition date ("Добавлена: 24 августа 2020"); null when unknown. */
    val addedAtMs: Long?,
    val tracks: List<KnigavuheTrack>,
    /**
     * Ground truth for the exclusion rule (owner decision + review finding 1):
     * at least one track with error == 0 whose URL matches the Knigavuhe CDN
     * audio pattern. Paid books (Litres audiotrial URLs) and intro-only pages
     * (no track block) are both false.
     */
    val playable: Boolean,
    /**
     * The book page's series block, verbatim. UNLABELLED entries come first
     * and are sibling editions/recordings of the same work (verified against
     * the fixture: most-trollejj lists its three variants before the labelled
     * series volumes); labelled entries carry the position ("1.", "4.1.").
     * K3 consumes the labelled entries for ordering and the unlabelled ones
     * as alternate-recording candidates.
     */
    val serieItems: List<KnigavuheSerieItem>,
    /**
     * The page's aggregate rating (schema.org itemprop meta tags, verified
     * against fixture book_most_trolley.html: ratingValue 3.8 / ratingCount
     * 24). Null when the page carries none.
     */
    val rating: Double? = null,
    val ratingCount: Int? = null,
)

/** One instalment listed on a series block/page, position label verbatim. */
data class KnigavuheSerieItem(
    val positionLabel: String?,
    val bookSlug: String,
    val title: String,
)

/** One RSS item (the recent-additions feed). */
data class KnigavuheRssItem(
    val bookUrl: String,
    val rawTitle: String,
    val publishedAtMs: Long?,
    val description: String?,
)

/** A genre from the /genres/ index (static vocabulary source, finding 13). */
data class KnigavuheGenre(val slug: String, val label: String)

/**
 * The series page header (verified against series_khimerolog.html,
 * 2026-12-07): "Цикл «Name»" plus the author links. The series-page CARDS
 * carry no authors, so this header is the authoritative name/author source
 * for cross-provider matching.
 */
data class KnigavuheSeriesInfo(val name: String, val authors: List<String>)

/**
 * Parses knigavuhe.org listing pages, book pages, series pages, the genre
 * index and the RSS feed. Selectors are documented against the recorded
 * fixtures in app/src/test/fixtures/knigavuhe/ the way AknigaScraper does.
 *
 * Card structure (div.bookitem):
 * - a.bookitem_cover[href] -> /book/<slug>/ or /paid/book/<slug>/; img.bookitem_cover_img -> cover
 * - a.bookitem_name -> title (nested span.highlight_keyword)
 * - span.bookitem_author a -> author ("Имя Фамилия" order)
 * - div.bookitem_genre a -> genre
 * - span.single_reader a -> narrator ("Читает" block)
 * - block with span.bookitem_icon.-serie -> Цикл «a[href=/series/<slug>/]»
 * - span.bookitem_meta_time -> total duration ("22 минуты", "11 часов 49 минут")
 * - div.bookitem_about -> description snippet
 * - span.bookitem_icon.-views -> stats block (absent on intro-only/paid cards in the corpus)
 *
 * Book page:
 * - span.book_title_name / og:title; div.book_genre_pretitle a -> genre
 * - og:description / og:image; <link rel="canonical">
 * - "Добавлена: <day> <russian month> <year>"
 * - div.book_serie_block_title a -> series; div.book_serie_block_item -> instalments with span.book_serie_block_item_index
 * - `new BookPlayer(<id>, [tracks])` embedded JSON: tracks carry {id,title,url,error,duration,duration_float,player_data}
 * - cur.book = {"id":<numeric>,...} (the audio path id)
 */
@Singleton
class KnigavuheScraper internal constructor(
    private val httpClient: KnigavuheHttpClient,
    private val json: Json,
    internal val baseUrl: String,
) {

    @Inject
    constructor(httpClient: KnigavuheHttpClient, json: Json) :
        this(httpClient, json, KnigavuheHttpClient.BASE_URL)

    // --- Fetching (each method fetches then parses) ---

    suspend fun search(query: String, page: Int): List<KnigavuheSearchResult> =
        withContext(Dispatchers.IO) {
            val url = "$baseUrl/search/?q=${encode(query)}&page=${page + 1}"
            parseSearchCards(httpClient.fetchHtml(url))
        }

    suspend fun genre(slug: String, page: Int): List<KnigavuheSearchResult> =
        withContext(Dispatchers.IO) {
            val url = "$baseUrl/genre/$slug/?page=${page + 1}"
            parseSearchCards(httpClient.fetchHtml(url))
        }

    suspend fun listing(path: String, page: Int): List<KnigavuheSearchResult> =
        withContext(Dispatchers.IO) {
            // Author/narrator listing pages share the card structure.
            val sep = if (path.contains("?")) "&" else "?"
            val url = "$baseUrl$path$sep${if (page > 0) "page=${page + 1}" else ""}"
            parseSearchCards(httpClient.fetchHtml(url))
        }

    suspend fun bookPage(bookUrl: String): KnigavuheBookPage =
        withContext(Dispatchers.IO) {
            val url = if (bookUrl.startsWith("http")) bookUrl else "$baseUrl/book/$bookUrl/"
            parseBookPage(httpClient.fetchHtml(url, referer = baseUrl), url)
        }

    /**
     * Series page as full cards (K2): entity pages map them to books with the
     * verbatim position labels (bookitem_serie_index).
     */
    suspend fun seriesCards(slug: String): List<KnigavuheSearchResult> =
        withContext(Dispatchers.IO) {
            val url = "$baseUrl/series/$slug/"
            parseSearchCards(httpClient.fetchHtml(url))
        }

    /** Fetches and parses the series page header (name + authors). */
    suspend fun seriesInfo(slug: String): KnigavuheSeriesInfo? =
        withContext(Dispatchers.IO) {
            val url = "$baseUrl/series/$slug/"
            catching { parseSeriesInfo(httpClient.fetchHtml(url)) }.getOrNull()
        }

    /** Pure parse of the page_title header block. */
    fun parseSeriesInfo(html: String): KnigavuheSeriesInfo? {
        val doc = Jsoup.parse(html)
        val header = doc.selectFirst("div.page_title") ?: return null
        // "Цикл «Химеролог»" - the bold/name segment inside the guillemets.
        val name = header.selectFirst("b")?.text()?.trim()?.ifBlank { null }
            ?: Regex("«(.+?)»").find(header.text())?.groupValues?.get(1)?.trim()
            ?: return null
        val authors = header.select("a[href^=/author/]").map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        return KnigavuheSeriesInfo(name = name, authors = authors)
    }

    suspend fun series(slug: String): List<KnigavuheSerieItem> =
        withContext(Dispatchers.IO) {
            val url = "$baseUrl/series/$slug/"
            parseSeriesItems(httpClient.fetchHtml(url))
        }

    suspend fun recentReleases(): List<KnigavuheRssItem> =
        withContext(Dispatchers.IO) {
            parseRss(httpClient.fetchHtml("$baseUrl/rss/"))
        }

    suspend fun genres(): List<KnigavuheGenre> =
        withContext(Dispatchers.IO) {
            parseGenresIndex(httpClient.fetchHtml("$baseUrl/genres/"))
        }

    // --- Parsing (pure; exercised against fixtures) ---

    fun parseSearchCards(html: String): List<KnigavuheSearchResult> {
        val doc = Jsoup.parse(html)
        return doc.select("div.bookitem").mapNotNull { card -> parseCard(card) }
    }

    private fun parseCard(card: Element): KnigavuheSearchResult? {
        val cover = card.selectFirst("a.bookitem_cover") ?: return null
        val href = cover.attr("href").trim()
        if (!href.startsWith("/book/") && !href.startsWith("/paid/book/")) return null
        val paid = href.startsWith("/paid/book/")
        val slug = href.trim('/').substringAfterLast('/')
        val titleEl = card.selectFirst("a.bookitem_name")
        val title = titleEl?.text()?.trim().orEmpty()
        if (title.isEmpty()) return null
        val author = card.selectFirst("span.bookitem_author a")?.text()?.trim().orEmpty()
        val genre = card.selectFirst("div.bookitem_genre a")?.text()?.trim()?.ifBlank { null }
        val narrator = card.selectFirst("span.single_reader a")?.text()?.trim()?.ifBlank { null }
        val serieLink = card.selectFirst("span.bookitem_icon.-serie")
            ?.parent()?.selectFirst("a[href^=/series/]")
        val seriesId = serieLink?.attr("href")?.trim('/')?.substringAfterLast('/')?.ifBlank { null }
        val seriesName = serieLink?.text()?.trim()?.ifBlank { null }
        val durationText = card.selectFirst("span.bookitem_meta_time")?.text()?.trim()
        val description = card.selectFirst("div.bookitem_about")?.text()?.trim()?.ifBlank { null }
        val hasStats = card.selectFirst("span.bookitem_icon.-views") != null
        val authorSlug = card.selectFirst("span.bookitem_author a[href^=/author/]")
            ?.attr("href")?.trim('/')?.substringAfterLast('/')?.ifBlank { null }
        val narratorSlug = card.selectFirst("span.single_reader a[href^=/reader/]")
            ?.attr("href")?.trim('/')?.substringAfterLast('/')?.ifBlank { null }
        val genreSlug = card.selectFirst("div.bookitem_genre a[href^=/genre/]")
            ?.attr("href")?.trim('/')?.substringAfterLast('/')?.ifBlank { null }
        val serieIndexLabel = card.selectFirst("span.bookitem_serie_index")
            ?.text()?.trim()?.ifBlank { null }
        return KnigavuheSearchResult(
            bookId = slug,
            url = "$baseUrl$href",
            title = title,
            author = author,
            genre = genre,
            narrator = narrator,
            seriesId = seriesId,
            seriesName = seriesName,
            durationMs = parseDurationText(durationText),
            coverUrl = card.selectFirst("img.bookitem_cover_img")?.attr("src")?.ifBlank { null },
            description = description,
            hasStatsBlock = hasStats,
            paid = paid,
            authorSlug = authorSlug,
            narratorSlug = narratorSlug,
            genreSlug = genreSlug,
            serieIndexLabel = serieIndexLabel,
        )
    }

    fun parseBookPage(html: String, url: String): KnigavuheBookPage {
        val doc = Jsoup.parse(html)
        val meta = { name: String ->
            doc.selectFirst("meta[name=$name], meta[property=$name]")?.attr("content")
                ?.ifBlank { null }
        }
        val slug = url.trim('/').substringAfterLast('/')
        val title = doc.selectFirst("span.book_title_name")?.text()?.trim()?.ifBlank { null }
            ?: meta("og:title")
        val author = doc.selectFirst("span[itemprop=author] a")?.text()?.trim()
            ?.ifBlank { null }
        val genre = doc.selectFirst("div.book_genre_pretitle a")?.text()?.trim()?.ifBlank { null }
        val description = meta("og:description")?.ifBlank { null }
        val cover = meta("og:image")
        val serieLink = doc.selectFirst("div.book_serie_block_title a[href^=/series/]")
        val seriesId = serieLink?.attr("href")?.trim('/')?.substringAfterLast('/')?.ifBlank { null }
        val seriesName = serieLink?.text()?.trim()?.ifBlank { null }
        // The label and value sit in sibling nodes: anchor the regex on the
        // label itself so an unrelated date elsewhere on the page cannot win.
        val addedAt = ADDED_LABEL_DATE_REGEX.find(doc.body()?.text().orEmpty())
            ?.let { parseRussianDate(it.groupValues[1]) }
        // Aggregate rating: schema.org itemprop meta tags on the book page.
        val rating = doc.selectFirst("meta[itemprop=ratingValue]")?.attr("content")
            ?.trim()?.toDoubleOrNull()
        val ratingCount = doc.selectFirst("meta[itemprop=ratingCount]")?.attr("content")
            ?.trim()?.toIntOrNull()
        val tracks = parseTracks(html)
        val playable = playableTracks(tracks).isNotEmpty()
        val serieItems = doc.select("div.book_serie_block_item").mapNotNull { item ->
            val a = item.selectFirst("a[href^=/book/]") ?: return@mapNotNull null
            val href = a.attr("href").trim()
            val s = href.trim('/').substringAfterLast('/')
            if (s.isEmpty()) return@mapNotNull null
            KnigavuheSerieItem(
                positionLabel = item.selectFirst("span.book_serie_block_item_index")?.text()?.trim()
                    ?.ifBlank { null },
                bookSlug = s,
                title = a.text().trim(),
            )
        }
        return KnigavuheBookPage(
            bookId = slug,
            url = url,
            title = title,
            author = author,
            genre = genre,
            description = description,
            coverUrl = cover,
            seriesId = seriesId,
            seriesName = seriesName,
            addedAtMs = addedAt,
            tracks = tracks,
            playable = playable,
            serieItems = serieItems,
            rating = rating,
            ratingCount = ratingCount,
        )
    }

    /**
     * Extracts the `new BookPlayer(<id>, [tracks])` JSON array by bracket matching.
     *
     * Per-track parsing (review remediation M9): each element is decoded on
     * its own, every field reads through `contentOrNull` (a JSON `null` must
     * not throw), and an entry that cannot be parsed is skipped - one broken
     * track never discards the whole list.
     */
    fun parseTracks(html: String): List<KnigavuheTrack> {
        val marker = "new BookPlayer("
        val start = html.indexOf(marker)
        if (start < 0) return emptyList()
        val arrayStart = html.indexOf('[', start)
        if (arrayStart < 0) return emptyList()
        var depth = 0
        var inString = false
        var escaped = false
        var end = -1
        for (k in arrayStart until minOf(arrayStart + 400_000, html.length)) {
            val ch = html[k]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) {
                        end = k + 1
                        break
                    }
                }
            }
        }
        if (end < 0) return emptyList()
        val array = catching {
            json.parseToJsonElement(html.substring(arrayStart, end)).jsonArray
        }.getOrNull() ?: return emptyList()
        return array.mapNotNull { element ->
            val obj = catching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
            // A JSON null under player_data is JsonNull, not Kotlin null:
            // cast, never call (review remediation M9). F5 review fix 15:
            // every field read casts to JsonPrimitive instead of calling
            // .jsonPrimitive - an object or array in a field must yield null,
            // not throw out of parseTracks.
            val playerData = obj["player_data"] as? kotlinx.serialization.json.JsonObject
            fun str(name: String): String? = (obj[name] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            KnigavuheTrack(
                id = str("id")?.toLongOrNull() ?: -1L,
                title = str("title").orEmpty(),
                url = str("url").orEmpty(),
                durationSec = (obj["duration_float"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                    ?: str("duration")?.toDoubleOrNull(),
                error = str("error")?.toIntOrNull() ?: 0,
                playerTitle = playerData?.get("title")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull },
                playerAuthors = playerData?.get("authors")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull },
                playerReaders = playerData?.get("readers")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull },
                playerSeries = playerData?.get("series")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull },
            )
        }
    }

    fun parseSeriesItems(html: String): List<KnigavuheSerieItem> {
        val doc = Jsoup.parse(html)
        return doc.select("div.bookitem").mapNotNull { card ->
            val a = card.selectFirst("a.bookitem_name[href^=/book/]")
                ?: card.selectFirst("a.bookitem_cover[href^=/book/]")
                ?: return@mapNotNull null
            val href = a.attr("href").trim()
            val slug = href.trim('/').substringAfterLast('/')
            if (slug.isEmpty()) return@mapNotNull null
            val label = card.selectFirst("span.bookitem_serie_index")?.text()?.trim()
                ?.ifBlank { null }
            KnigavuheSerieItem(
                positionLabel = label,
                bookSlug = slug,
                title = a.text().trim().removePrefix(label.orEmpty()).trim(),
            )
        }
    }

    fun parseRss(xml: String): List<KnigavuheRssItem> {
        val doc = Jsoup.parse(xml, "", org.jsoup.parser.Parser.xmlParser())
        return doc.select("item").mapNotNull { item ->
            val link = item.selectFirst("link")?.text()?.trim()?.ifBlank { null }
                ?: item.selectFirst("guid")?.text()?.trim()?.ifBlank { null }
                ?: return@mapNotNull null
            val title = item.selectFirst("title")?.text()?.trim().orEmpty()
            val pubDate = item.selectFirst("pubDate")?.text()?.trim()
            val description = item.selectFirst("description")?.text()?.trim()?.ifBlank { null }
            KnigavuheRssItem(
                bookUrl = link,
                rawTitle = title,
                publishedAtMs = parseRfc822Date(pubDate),
                description = description,
            )
        }
    }

    fun parseGenresIndex(html: String): List<KnigavuheGenre> {
        val doc = Jsoup.parse(html)
        val seen = mutableSetOf<String>()
        val out = mutableListOf<KnigavuheGenre>()
        for (a in doc.select("a[href^=/genre/]")) {
            val slug = a.attr("href").trim('/').substringAfterLast('/').ifBlank { continue }
            val label = a.text().trim().ifBlank { continue }
            if (seen.add(slug)) out.add(KnigavuheGenre(slug, label))
        }
        return out
    }

    // --- Value parsing ---

    companion object {
        /** The CDN audio path: https://s<NN>.knigavuhe.org/<n>/audio/<bookId>/<hash>/<file>.mp3 */
        private val CDN_AUDIO_REGEX =
            Regex("""https://s\d+\.knigavuhe\.org/\d+/audio/\d+/[a-f0-9]+/[^/]+\.mp3""")

        /**
         * M9 (review remediation): a track is PLAYABLE only when it carries
         * error == 0 AND its URL matches the CDN audio pattern. Tracks failing
         * either check are skipped everywhere - the playable verdict, the
         * chapter list and every duration sum are built from this predicate.
         */
        fun isPlayableTrack(track: KnigavuheTrack): Boolean =
            track.error == 0 && CDN_AUDIO_REGEX.matches(track.url)

        /** The playable subset of a page's tracks (M9). */
        fun playableTracks(tracks: List<KnigavuheTrack>): List<KnigavuheTrack> =
            tracks.filter { isPlayableTrack(it) }
        private val ADDED_DATE_REGEX =
            Regex("(\\d{1,2})\\s+([а-яё]+)\\s+(\\d{4})")
        private val ADDED_LABEL_DATE_REGEX =
            Regex("Добавлена:\\s*(\\d{1,2}\\s+[а-яё]+\\s+\\d{4})")
        private val RU_MONTHS = mapOf(
            "января" to 1, "февраля" to 2, "марта" to 3, "апреля" to 4,
            "мая" to 5, "июня" to 6, "июля" to 7, "августа" to 8,
            "сентября" to 9, "октября" to 10, "ноября" to 11, "декабря" to 12,
        )

        fun encode(value: String): String = URLEncoder.encode(value.trim(), "UTF-8")

        /** "22 минуты" / "11 часов 49 минут" / "1 час" -> millis; null when unparseable. */
        fun parseDurationText(text: String?): Long? {
            if (text.isNullOrBlank()) return null
            val hours = HOURS_REGEX.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val minutes = MINUTES_REGEX.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            if (hours == 0L && minutes == 0L) return null
            return (hours * 3600L + minutes * 60L) * 1000L
        }

        private val HOURS_REGEX = Regex("""(\d+)\s*час""")
        private val MINUTES_REGEX = Regex("""(\d+)\s*мин""")

        /** Knigavuhe prints its dates in the site's zone (F8.3/H24). */
        private val MOSCOW = java.util.TimeZone.getTimeZone("Europe/Moscow")

        /**
         * "24 августа 2020" -> epoch millis; null when unparseable. Knigavuhe
         * prints day-precision dates in the site's own zone (review
         * remediation F8.3, finding H24): the millis are midnight in
         * Europe/Moscow, never in whatever zone the device happens to sit in -
         * the scan compares them against the baseline day in the same zone.
         */
        fun parseRussianDate(text: String?): Long? {
            if (text.isNullOrBlank()) return null
            val m = ADDED_DATE_REGEX.find(text) ?: return null
            val (dayStr, monthWord, yearStr) = m.destructured
            val month = RU_MONTHS[monthWord.lowercase()] ?: return null
            val day = dayStr.toIntOrNull() ?: return null
            val year = yearStr.toIntOrNull() ?: return null
            return catching {
                java.util.Calendar.getInstance(MOSCOW).apply {
                    clear()
                    set(year, month - 1, day, 0, 0, 0)
                }.timeInMillis
            }.getOrNull()
        }

        /** "Mon, 07 Dec 2026 14:00:03 +0300" -> epoch millis; null when unparseable. */
        fun parseRfc822Date(text: String?): Long? {
            if (text.isNullOrBlank()) return null
            return catching {
                java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", java.util.Locale.ENGLISH)
                    .parse(text)?.time
            }.getOrNull()
        }
    }
}