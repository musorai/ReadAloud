// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.akniga

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.util.catching
import javax.inject.Inject
import javax.inject.Singleton

/** One parsed search/update card from akniga listing pages. */
data class AknigaSearchResult(
    val bookId: String,
    val url: String,
    val title: String,
    val author: String,
    val genre: String?,
    val coverUrl: String?,
)

/**
 * One parsed akniga listing page (review remediation F5.0/M10): the cards
 * plus the RAW page's fullness. [fullPage] is judged against akniga's
 * 12-card page size BEFORE any filtering, because exclusions (subscription
 * cards) can legitimately shrink a full page.
 */
data class AknigaListingPage(
    val results: List<AknigaSearchResult>,
    val fullPage: Boolean,
)

/** JSON-LD metadata from a book page. */
data class AknigaBookMetadata(
    val title: String?,
    val author: String?,
    val genre: String?,
    val description: String?,
    val coverUrl: String?,
    /**
     * Series identity from the "Серия" block (verified against the fixture
     * book_page_himerolog_series.html, 2026-12-07): the link text carries
     * "Name (position)". The slug is the URL's last path segment. Position
     * stays verbatim as the site gives it (no coercion).
     */
    val seriesName: String? = null,
    val seriesId: String? = null,
    val seriesPosition: String? = null,
    /**
     * Aggregate rating from the JSON-LD Book (aggregateRating.ratingValue /
     * ratingCount; fixture book_page.html: 5 / 2). Null when absent.
     */
    val rating: Double? = null,
    val ratingCount: Int? = null,
)

/**
 * One book on an akniga series page (the listing is caption/author cards).
 *
 * [id] is the card's `data-bid` (review remediation F5.1, finding C5): the
 * akniga book id, so the merged series view carries real identities.
 * [url] keeps the card's own book link for detail routing. [positionLabel]
 * stays null: the site's `span.number` markers are NOT treated as series
 * positions until a recorded multi-volume akniga series fixture with a
 * numbering gap proves the marker is one (none is recorded yet - the only
 * recorded series page carries a single volume), so positions are never
 * invented.
 */
data class AknigaSeriesBook(
    val id: String,
    val url: String,
    val title: String,
    val author: String?,
    val positionLabel: String? = null,
)

/** A parsed akniga series page: the series name plus its books, in page order. */
data class AknigaSeriesPage(
    val name: String,
    val books: List<AknigaSeriesBook>,
)

/**
 * Parses akniga.org listing pages (search, /updated/) and book pages.
 *
 * Result card structure (verified against fixtures 2026-12-05):
 * - div[class*="pageBooks"] with data-bid="{bid}"
 * - a[href^="https://akniga.org/"] -> book page (first non-section link)
 * - img.topic or picture img -> cover
 * - h2.caption__article-main -> "Author - Title" (en dash separator)
 * - a.section__title span -> genre
 */
@Singleton
class AknigaScraper @Inject constructor(
    private val httpClient: AknigaHttpClient,
    private val json: Json,
) {

    suspend fun search(query: String, page: Int): AknigaListingPage = withContext(Dispatchers.IO) {
        val url = if (page == 0) {
            "${httpClient.baseUrl}/search/books/?q=${encode(query)}"
        } else {
            // The site paginates /page2/ for the second page (verified
            // 2026-12-05 on /updated/; review remediation M10 applies the same
            // rule to every akniga listing path).
            "${httpClient.baseUrl}/search/books/page${page + 1}/?q=${encode(query)}"
        }
        parseListing(httpClient.fetchHtml(url))
    }

    /**
     * Browse a section (genre) by slug, e.g. "fantasy", "detskie".
     * Section pages use the same pageBooks card structure as search,
     * with pagination at /section/{slug}/pageN/ (verified 2026-12-05).
     */
    suspend fun getSection(slug: String, page: Int): AknigaListingPage = withContext(Dispatchers.IO) {
        val url = if (page == 0) {
            "${httpClient.baseUrl}/section/$slug/"
        } else {
            "${httpClient.baseUrl}/section/$slug/page${page + 1}/"
        }
        parseListing(httpClient.fetchHtml(url))
    }

    /** Newest-updated books, one page per call. The site paginates at /updated/pageN/
     * with N starting at 2 for the second page (links verified 2026-12-05). */
    suspend fun getUpdated(page: Int = 0): AknigaListingPage = withContext(Dispatchers.IO) {
        val url = if (page == 0) {
            "${httpClient.baseUrl}/updated/"
        } else {
            "${httpClient.baseUrl}/updated/page${page + 1}/"
        }
        parseListing(httpClient.fetchHtml(url))
    }

    /** Fetches a book page and extracts JSON-LD metadata. Returns null on any failure. */
    suspend fun fetchBookMetadata(bookUrl: String): AknigaBookMetadata? = withContext(Dispatchers.IO) {
        catching {
            parseBookPage(httpClient.fetchHtml(bookUrl))
        }.getOrNull()
    }

    /**
     * Fetches and parses a series page (K3, provider design 4; parse fixed by
     * review remediation F5.1, finding C5). Akniga series slugs are the
     * Cyrillic name itself, so a probe by name is one GET. The JSON-LD
     * BookSeries name is authoritative; its hasPart UNDERCOUNTS the visible
     * listing (verified: 1 entry in JSON-LD vs 8+ links on the page), so the
     * visible cards are the source of truth and the page is never claimed
     * complete.
     */
    suspend fun seriesList(name: String): AknigaSeriesPage? = withContext(Dispatchers.IO) {
        val url = "${httpClient.baseUrl}/series/${encode(name)}/"
        // F5 review fix 4: a FETCH failure propagates (the caller reports the
        // dead page instead of an empty series); null now means only "the page
        // parsed and holds no series books".
        parseSeriesPage(httpClient.fetchHtml(url))
    }

    /**
     * Pure parsing of a series page, testable against fixtures.
     *
     * Only the SERIES CARDS are read (`.content__main__articles--series-item`,
     * falling back to the generic `pageBooks` cards; review remediation F5.1,
     * finding C5): `data-bid` becomes the book id, author and title come from
     * `h2.caption__article-main` via [splitAuthorTitle] exactly as [parseCard]
     * splits them, so cross-provider matching gets real authors. The sidebar
     * ("recommended" small cards) and `#fragment` links are ignored - the old
     * parse took EVERY root-level akniga link and turned sidebar picks into
     * phantom series members ("the Химеролог anthology").
     */
    internal fun parseSeriesPage(html: String): AknigaSeriesPage? {
        val doc = Jsoup.parse(html)
        val name = extractJsonLdSeriesName(doc)
            ?: doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null }
            ?: return null
        val cards = doc.select("""div.content__main__articles--series-item""")
            .ifEmpty { doc.select("""div[class*="pageBooks"]""") }
        val books = mutableListOf<AknigaSeriesBook>()
        val seen = mutableSetOf<String>()
        for (card in cards) {
            // F5 review fix 6: subscription-only cards ("Подписка") are
            // excluded here exactly as parseCard excludes them from search -
            // the audio is not part of a normal session (K1.6/F5.3).
            val preview = card.selectFirst("span.caption__article-preview")?.text()?.trim()
            if (preview == SUBSCRIPTION_MARKER) continue
            val bookId = card.attr("data-bid").takeIf { it.isNotBlank() && it != "0" }
                ?: continue
            if (!seen.add(bookId)) continue
            // The book link: the card's own page link (never a #fragment and
            // never a section/author/performer/series index link).
            val bookLink = card.select("""a[href^="https://akniga.org/"]""")
                .firstOrNull { a ->
                    val path = a.attr("href").removePrefix("https://akniga.org/")
                    path.isNotBlank() && !path.contains('#') &&
                        !path.startsWith("section/") && !path.startsWith("author/") &&
                        !path.startsWith("performer/") && !path.startsWith("series/")
                } ?: continue
            val (author, title) = splitAuthorTitle(
                card.selectFirst("h2.caption__article-main")?.text()?.trim(),
            )
            books.add(
                AknigaSeriesBook(
                    id = bookId,
                    url = bookLink.attr("href"),
                    title = title ?: "Unknown",
                    author = author,
                    // span.number is not proven to be a series position: null
                    // until a recorded multi-volume fixture with a gap says so.
                    positionLabel = null,
                ),
            )
        }
        if (books.isEmpty()) return null
        return AknigaSeriesPage(name = name, books = books)
    }

    private fun extractJsonLdSeriesName(doc: Document): String? {
        for (script in doc.select("""script[type="application/ld+json"]""")) {
            catching {
                val root = json.parseToJsonElement(script.data())
                val graph = (root as? JsonObject)?.get("@graph")
                val items = (graph as? kotlinx.serialization.json.JsonArray) ?: continue
                for (element in items) {
                    val obj = element as? JsonObject ?: continue
                    if (obj["@type"]?.jsonPrimitiveOrNull() == "BookSeries") {
                        return obj["name"]?.jsonPrimitiveOrNull()?.trim()?.ifBlank { null }
                    }
                }
            }
        }
        return null
    }

    /** Pure parsing, testable against fixtures. */
    internal fun parseBookPage(html: String): AknigaBookMetadata? {
        val doc = Jsoup.parse(html)
        val ldBook = extractJsonLdBook(doc)
        val series = parseSeriesIdentity(doc)
        if (ldBook == null && series == null) return null
        return AknigaBookMetadata(
            title = ldBook?.get("name")?.jsonPrimitiveOrNull(),
            author = (ldBook?.get("author") as? JsonObject)?.get("name")?.jsonPrimitiveOrNull(),
            genre = ldBook?.get("genre")?.jsonPrimitiveOrNull(),
            description = ldBook?.get("description")?.jsonPrimitiveOrNull(),
            coverUrl = ldBook?.get("image")?.jsonPrimitiveOrNull(),
            seriesName = series?.first,
            seriesId = series?.second,
            seriesPosition = series?.third,
            rating = (ldBook?.get("aggregateRating") as? JsonObject)
                ?.get("ratingValue")?.jsonPrimitiveOrNull()?.toDoubleOrNull(),
            ratingCount = (ldBook?.get("aggregateRating") as? JsonObject)
                ?.get("ratingCount")?.jsonPrimitiveOrNull()?.toIntOrNull(),
        )
    }

    /**
     * The "Серия" block (about--series): the link href carries the series slug
     * and the text "Name (position)" - the position stays verbatim as the
     * site gives it. Returns (name, slug, position) or null.
     */
    internal fun parseSeriesIdentity(doc: Document): Triple<String?, String?, String?>? {
        val link = doc.selectFirst("""div.about--series a[href*="/series/"]""") ?: return null
        val href = link.attr("href").removePrefix("https://akniga.org/").trim('/')
        // The slug is percent-encoded in the href; decode it once so the
        // identity is the plain name (akniga series slugs ARE the name) and
        // downstream routing encodes exactly once (no double-encoding).
        val rawSlug = href.substringAfterLast('/', "")
        val slug = catching {
            java.net.URLDecoder.decode(rawSlug, "UTF-8")
        }.getOrDefault(rawSlug).trim().ifBlank { return null }
        val text = link.text().trim()
        // "Химеролог (1)" -> name "Химеролог", position "1" (verbatim digits).
        val m = SERIES_POSITION_REGEX.find(text)
        val name = (if (m != null) text.removeRange(m.range).trim() else text).ifBlank { null }
        val position = m?.groupValues?.get(1)?.ifBlank { null }
        return Triple(name, slug, position)
    }

    private companion object {
        val SERIES_POSITION_REGEX = Regex("""\(([^)]+)\)\s*$""")
        /** akniga serves 12-card listing pages (search fixture, 2026-12-05). */
        const val AKNIGA_PAGE_SIZE = 12
        /** Subscription-only card marker ("Подписка"); excluded like paid books (F5.3). */
        const val SUBSCRIPTION_MARKER = "Подписка"
    }

    internal fun parseListing(html: String): AknigaListingPage {
        val doc = Jsoup.parse(html)
        val cards = doc.select("""div[class*="pageBooks"]""")
        val results = cards.mapNotNull { card -> parseCard(card) }
        // fullPage judges the RAW page (review remediation F5.0/M10): akniga
        // serves 12-card pages; anything shorter is the last page.
        return AknigaListingPage(results = results, fullPage = cards.size >= AKNIGA_PAGE_SIZE)
    }

    private fun parseCard(card: Element): AknigaSearchResult? {
        // Subscription-only cards ("Подписка") are excluded from search,
        // series and updated pages (review remediation F5.3), matching the
        // K1.6 paid-book rule: the audio is not part of a normal session.
        val preview = card.selectFirst("span.caption__article-preview")?.text()?.trim()
        if (preview == SUBSCRIPTION_MARKER) return null

        val bookId = card.attr("data-bid").takeIf { it.isNotBlank() && it != "0" } ?: return null

        // First link to a book page (skip /section/, /author/ etc.)
        val bookLink = card.select("""a[href^="https://akniga.org/"]""")
            .firstOrNull { a ->
                val path = a.attr("href").removePrefix("https://akniga.org/")
                path.isNotBlank() && !path.startsWith("section/") && !path.startsWith("author/") &&
                    !path.startsWith("performer/") && !path.startsWith("series/")
            } ?: return null

        val titleRaw = card.selectFirst("h2.caption__article-main")?.text()?.trim()
        val (author, title) = splitAuthorTitle(titleRaw)

        val genre = card.selectFirst("a.section__title span")?.text()?.trim()?.takeIf { it.isNotBlank() }

        val cover = card.selectFirst("img.topic")?.attr("abs:src")
            ?.takeIf { it.isNotBlank() }
            ?: card.selectFirst("picture img")?.attr("abs:src")
                ?.takeIf { it.isNotBlank() }

        return AknigaSearchResult(
            bookId = bookId,
            url = bookLink.attr("href"),
            title = title ?: titleRaw ?: "Unknown",
            author = author ?: "Unknown",
            genre = genre,
            coverUrl = cover,
        )
    }

    /** "Вечеров Сергей – Ежик Пушок" -> ("Вечеров Сергей", "Ежик Пушок") */
    internal fun splitAuthorTitle(raw: String?): Pair<String?, String?> {
        if (raw.isNullOrBlank()) return null to null
        // en dash or hyphen surrounded by spaces separates author and title
        val parts = raw.split(Regex("\\s+[–—-]\\s+"), limit = 2)
        return if (parts.size == 2) parts[0].trim() to parts[1].trim() else null to raw.trim()
    }

    private fun extractJsonLdBook(doc: Document): JsonObject? {
        for (script in doc.select("""script[type="application/ld+json"]""")) {
            val text = script.data()
            catching {
                val root = json.parseToJsonElement(text)
                val graph = (root as? JsonObject)?.get("@graph")
                if (graph != null) {
                    val items = (graph as kotlinx.serialization.json.JsonArray)
                    for (element in items) {
                        val obj = element as? JsonObject ?: continue
                        if (obj["@type"]?.jsonPrimitiveOrNull() == "Book") return obj
                    }
                } else if ((root as? JsonObject)?.get("@type")?.jsonPrimitiveOrNull() == "Book") {
                    return root as JsonObject
                }
            }
        }
        return null
    }

    private fun kotlinx.serialization.json.JsonElement?.jsonPrimitiveOrNull(): String? =
        (this as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

    private fun encode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}