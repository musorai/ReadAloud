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

    /** Pure parsing, testable against fixtures. */
    internal fun parseBookPage(html: String): AknigaBookMetadata? {
        val doc = Jsoup.parse(html)
        val ldBook = extractJsonLdBook(doc) ?: return null
        return AknigaBookMetadata(
            title = ldBook["name"]?.jsonPrimitiveOrNull(),
            author = (ldBook["author"] as? JsonObject)?.get("name")?.jsonPrimitiveOrNull(),
            genre = ldBook["genre"]?.jsonPrimitiveOrNull(),
            description = ldBook["description"]?.jsonPrimitiveOrNull(),
            coverUrl = ldBook["image"]?.jsonPrimitiveOrNull(),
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