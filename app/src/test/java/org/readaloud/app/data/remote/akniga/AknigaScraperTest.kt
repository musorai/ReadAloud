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
}