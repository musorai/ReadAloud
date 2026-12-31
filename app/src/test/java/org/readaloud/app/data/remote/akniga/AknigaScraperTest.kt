// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.akniga

import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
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
        httpClient = AknigaHttpClient(AknigaCrypto(), Json { ignoreUnknownKeys = true }, AknigaHttpClient.BASE_URL, OkHttpClient()),
        json = Json { ignoreUnknownKeys = true },
    )

    private fun fixture(name: String) = File("src/test/fixtures/akniga/$name").readText()

    @Test
    fun `parses search listing cards`() {
        val results = scraper.parseListing(fixture("search_page.html")).results
        // 12 raw cards; the "Подписка" card (bid 4203) is excluded (F5.3).
        assertEquals(11, results.size)
        assertTrue("subscription card excluded", results.none { it.bookId == "4203" })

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
    fun `listing page reports raw fullness against the 12-card page`() {
        // F5.0/M10: fullPage is judged on the RAW card count (12-card pages),
        // before the subscription exclusion shrinks the parsed list.
        val page = scraper.parseListing(fixture("search_page.html"))
        assertTrue("12 raw cards = a full page", page.fullPage)
        assertEquals(11, page.results.size)
    }

    @Test
    fun `all parsed results have ids and urls`() {
        val results = scraper.parseListing(fixture("search_page.html")).results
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
        // Aggregate rating from the JSON-LD Book (fixture: ratingValue 5,
        // ratingCount 2) - feeds the detail attribution card.
        assertEquals(5.0, metadata.rating)
        assertEquals(2, metadata.ratingCount)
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
    fun `series page skips subscription cards`() {
        // F5 review fix 6: parseSeriesPage applies the same "Подписка" filter
        // as parseCard - a subscription-only volume is never a series member
        // (the audio is not part of a normal session, K1.6/F5.3).
        val html = """
            <html><body>
            <h1>Тестовая Серия</h1>
            <div class="content__main__articles--series-item" data-id="1" data-bid="2001">
              <a href="https://akniga.org/test-series-kniga-1">link</a>
              <h2 class="caption__article-main">Автор Первый – Тестовая Серия. Книга 1</h2>
            </div>
            <div class="content__main__articles--series-item" data-id="2" data-bid="2002">
              <span class="caption__article-preview">Подписка</span>
              <a href="https://akniga.org/test-series-kniga-2">link</a>
              <h2 class="caption__article-main">Автор Первый – Тестовая Серия. Книга 2</h2>
            </div>
            </body></html>
        """.trimIndent()
        val page = scraper.parseSeriesPage(html)
        assertNotNull(page)
        assertEquals("Тестовая Серия", page!!.name)
        assertEquals("the subscription card is not a member", 1, page.books.size)
        assertEquals("2001", page.books.single().id)
    }

    @Test
    fun `series page parses name and book cards`() {
        // F5.1 (finding C5): ONLY the series cards are read - data-bid is the
        // id, author/title come from the caption via splitAuthorTitle - so
        // cross-provider matching gets real authors. The sidebar's "you may
        // also like" picks (Кристи Агата, Бойер and friends) are NOT series
        // members: the old parse turned them into a phantom anthology.
        val page = scraper.parseSeriesPage(fixture("series_himerolog.html"))
        assertNotNull(page)
        assertEquals("Химеролог", page!!.name)
        assertEquals(1, page.books.size)
        val book = page.books.single()
        assertEquals("106252", book.id)
        assertTrue(book.url.contains("idealnyy-mir-dlya-himerologa"))
        // The caption "Сапфир Олег, Альтергот Марк – Идеальный мир для
        // Химеролога. Книга 1" splits at the dash, exactly as parseCard does.
        assertEquals("Сапфир Олег, Альтергот Марк", book.author)
        assertEquals("Идеальный мир для Химеролога. Книга 1", book.title)
        // span.number is NOT a position (F5.1): null until a recorded
        // multi-volume fixture with a numbering gap proves otherwise.
        assertNull(book.positionLabel)
        // Sidebar picks never leak in: no Christie, no Boyer.
        assertTrue(page.books.none { it.author?.contains("Кристи") == true })
    }

    @Test
    fun `series page without a series name parses to null`() {
        assertNull(scraper.parseSeriesPage("<html><body>nothing here</body></html>"))
    }
}