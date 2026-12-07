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
)

/** One book on an akniga series page (the listing is caption/author cards). */
data class AknigaSeriesBook(
    val slug: String,
    val title: String,
    val author: String?,
    /** The site gives no position labels on series pages (verified): null. */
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

    suspend fun search(query: String, page: Int): List<AknigaSearchResult> = withContext(Dispatchers.IO) {
        val url = if (page == 0) {
            "${httpClient.baseUrl}/search/books/?q=${encode(query)}"
        } else {
            "${httpClient.baseUrl}/search/books/page$page/?q=${encode(query)}"
        }
        val html = httpClient.fetchHtml(url)
        parseListing(html)
    }

    /**
     * Browse a section (genre) by slug, e.g. "fantasy", "detskie".
     * Section pages use the same pageBooks card structure as search,
     * with pagination at /section/{slug}/pageN/ (verified 2026-12-05).
     */
    suspend fun getSection(slug: String, page: Int): List<AknigaSearchResult> = withContext(Dispatchers.IO) {
        val url = if (page == 0) {
            "${httpClient.baseUrl}/section/$slug/"
        } else {
            "${httpClient.baseUrl}/section/$slug/page$page/"
        }
        val html = httpClient.fetchHtml(url)
        parseListing(html)
    }

    /** Newest-updated books, one page per call. The site paginates at /updated/pageN/
     * with N starting at 2 for the second page (links verified 2026-12-05). */
    suspend fun getUpdated(page: Int = 0): List<AknigaSearchResult> = withContext(Dispatchers.IO) {
        val url = if (page == 0) {
            "${AknigaHttpClient.BASE_URL}/updated/"
        } else {
            "${AknigaHttpClient.BASE_URL}/updated/page${page + 1}/"
        }
        val html = httpClient.fetchHtml(url)
        parseListing(html)
    }

    /** Fetches a book page and extracts JSON-LD metadata. Returns null on any failure. */
    suspend fun fetchBookMetadata(bookUrl: String): AknigaBookMetadata? = withContext(Dispatchers.IO) {
        runCatching {
            parseBookPage(httpClient.fetchHtml(bookUrl))
        }.getOrNull()
    }

    /**
     * Fetches and parses a series page (K3, provider design 4). Akniga series
     * slugs are the Cyrillic name itself, so a probe by name is one GET. The
     * JSON-LD BookSeries name is authoritative; its hasPart UNDERCOUNTS the
     * visible listing (verified: 1 entry in JSON-LD vs 8+ links on the page),
     * so the visible cards are the source of truth and the page is never
     * claimed complete.
     */
    suspend fun seriesList(name: String): AknigaSeriesPage? = withContext(Dispatchers.IO) {
        val url = "${httpClient.baseUrl}/series/${encode(name)}/"
        runCatching {
            parseSeriesPage(httpClient.fetchHtml(url))
        }.getOrNull()
    }

    /** Pure parsing of a series page, testable against fixtures. */
    internal fun parseSeriesPage(html: String): AknigaSeriesPage? {
        val doc = Jsoup.parse(html)
        val name = extractJsonLdSeriesName(doc)
            ?: doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null }
            ?: return null
        val books = mutableListOf<AknigaSeriesBook>()
        val seen = mutableSetOf<String>()
        for (a in doc.select("""a[href^="https://akniga.org/"]""")) {
            val href = a.attr("href").removePrefix("https://akniga.org/").trim('/')
            if (href.isEmpty() || href.contains('/')) continue
            if (href in RESERVED_SERIES_PATHS || href == "index") continue
            if (!seen.add(href)) continue
            val img = a.selectFirst("img")
            val alt = img?.attr("alt")?.trim()?.ifBlank { null }
            val caption = a.selectFirst("span.caption")?.text()?.trim()?.ifBlank { null }
            val authorSpan = a.selectFirst("span.author")?.text()?.trim()?.ifBlank { null }
            val (author, title) = when {
                caption != null -> authorSpan to caption
                alt != null -> {
                    val split = splitAuthorTitle(alt)
                    if (split.first != null) split else null to alt
                }
                else -> null to a.text().trim().ifBlank { href }
            }
            books.add(
                AknigaSeriesBook(
                    slug = href,
                    title = title ?: href,
                    author = author?.trim()?.ifBlank { null },
                ),
            )
        }
        if (books.isEmpty()) return null
        return AknigaSeriesPage(name = name, books = books)
    }

    private fun extractJsonLdSeriesName(doc: Document): String? {
        for (script in doc.select("""script[type="application/ld+json"]""")) {
            runCatching {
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
        val slug = runCatching {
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
        val RESERVED_SERIES_PATHS = setOf(
            "sections", "authors", "performers", "search", "random", "updated",
        )
    }

    internal fun parseListing(html: String): List<AknigaSearchResult> {
        val doc = Jsoup.parse(html)
        val cards = doc.select("""div[class*="pageBooks"]""")
        return cards.mapNotNull { card -> parseCard(card) }
    }

    private fun parseCard(card: Element): AknigaSearchResult? {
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
            runCatching {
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