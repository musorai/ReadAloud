package org.readaloud.app.data.remote.akniga

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Scraper tests against RECORDED LIVE FIXTURES (app/src/test/fixtures/akniga/),
 * captured 2026-12-05.
 */
class AknigaScraperTest {

    private val scraper = AknigaScraper(
        httpClient = AknigaHttpClient(AknigaCrypto(), Json { ignoreUnknownKeys = true }),
        json = Json { ignoreUnknownKeys = true },
    )

    private fun fixture(name: String) = File("src/test/fixtures/akniga/$name").readText()

    @Test
    fun `parses search listing cards`() {
        val results = scraper.parseListing(fixture("search_page.html"))
        assertEquals(12, results.size)

        val first = results.first()
        assertEquals("103663", first.bookId)
        assertTrue(first.url.contains("vecherov-sergey-ezhik-pushok"))
        assertEquals("Ежик Пушок", first.title)
        assertEquals("Вечеров Сергей", first.author)
        assertEquals("Аудиосказки и рассказы для детей", first.genre)
        assertNotNull(first.coverUrl)
        assertTrue(first.coverUrl!!.startsWith("https://akniga.org/uploads/"))
    }

    @Test
    fun `all parsed results have ids and urls`() {
        val results = scraper.parseListing(fixture("search_page.html"))
        results.forEach { r ->
            assertTrue(r.bookId.isNotBlank())
            assertTrue(r.url.startsWith("https://akniga.org/"))
            assertTrue(r.title.isNotBlank())
        }
    }

    @Test
    fun `parses JSON-LD metadata from book page`() {
        val metadata = scraper.parseBookPage(fixture("book_page.html"))
        assertNotNull(metadata)
        assertEquals("Ежик Пушок", metadata!!.title)
        assertEquals("Вечеров Сергей", metadata.author)
        assertEquals("Аудиосказки и рассказы для детей", metadata.genre)
        assertNotNull(metadata.description)
        assertNotNull(metadata.coverUrl)
        assertTrue(metadata.coverUrl!!.contains("1200x"))
    }

    @Test
    fun `splits author and title on dash`() {
        assertEquals(
            "Сергей Козлов" to "Ежик в тумане",
            scraper.splitAuthorTitle("Сергей Козлов - Ежик в тумане"),
        )
        assertEquals(
            "Вечеров Сергей" to "Ежик Пушок",
            scraper.splitAuthorTitle("Вечеров Сергей – Ежик Пушок"),
        )
        assertEquals(null to null, scraper.splitAuthorTitle(null))
        assertEquals(null to "Single Title", scraper.splitAuthorTitle("Single Title"))
    }

    @Test
    fun `parseBookPage returns null when no JSON-LD present`() {
        assertNull(scraper.parseBookPage("<html><body>no ld here</body></html>"))
    }

    // --- K3: series identity and series listings (fixtures 2026-12-07) ---

    @Test
    fun `book page exposes series identity from the Серия block`() {
        val metadata = scraper.parseBookPage(fixture("book_page_himerolog_series.html"))
        assertNotNull(metadata)
        // The link text is "Химеролог (1)": name and verbatim position split.
        assertEquals("Химеролог", metadata!!.seriesName)
        assertEquals("1", metadata.seriesPosition)
        // The slug decodes to the plain name (akniga slugs ARE the name);
        // downstream routing encodes exactly once.
        assertEquals("Химеролог", metadata.seriesId)
        // JSON-LD metadata still parses alongside.
        assertNotNull(metadata.title)
    }

    @Test
    fun `series page parses name and book cards`() {
        val page = scraper.parseSeriesPage(fixture("series_himerolog.html"))
        assertNotNull(page)
        assertEquals("Химеролог", page!!.name)
        assertTrue(page.books.isNotEmpty())
        // The anthology: multiple distinct authors on one listing.
        val authors = page.books.mapNotNull { it.author }.toSet()
        assertTrue("anthology authors parsed: $authors", authors.size >= 3)
        assertTrue(authors.any { it.contains("Сапфир") })
        assertTrue(authors.any { it.contains("Кристи") })
        // Titles come from the caption spans; the first entry's alt text
        // carries "Authors - Title".
        assertTrue(page.books.any { it.title.contains("Идеальный мир") })
        assertTrue(page.books.any { it.title.contains("Лернейская Гидра") })
        // Akniga series pages carry NO position labels (verified): null.
        assertTrue(page.books.all { it.positionLabel == null })
        // Sidebar/recommended books are not part of the series: the parse
        // takes every root-level link on the page, and the fixture's series
        // section is the listing - the count stays bounded by the page.
        assertTrue(page.books.size <= 16)
    }

    @Test
    fun `series page without a series name parses to null`() {
        assertNull(scraper.parseSeriesPage("<html><body>nothing here</body></html>"))
    }
}