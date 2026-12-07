package org.readaloud.app.data.repository

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CatalogGenres
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget

/**
 * Knigavuhe entity support (K2, review findings 7/13/22): refs are derived
 * from search cards with slug identities and unknown counts (never invented);
 * entity pages read the author/narrator/genre/series listings; series
 * positions stay verbatim. Fixtures recorded 2026-12-07.
 */
class KnigavuheEntityHandlerTest {

    private lateinit var server: MockWebServer
    private lateinit var handler: KnigavuheEntityHandler

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        val json = Json { ignoreUnknownKeys = true }
        val client = KnigavuheHttpClient(base)
        val scraper = KnigavuheScraper(client, json, base)
        handler = KnigavuheEntityHandler(scraper)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val fixture = when {
                    path.startsWith("/search/") -> "search_most_trolley.html"
                    path.startsWith("/author/") -> "author_terri_pratchett.html"
                    path.startsWith("/reader/") -> "reader_anastasija_boronos.html"
                    path.startsWith("/genre/") -> "genre_fantastika.html"
                    path.startsWith("/series/") -> "series_ploskijj_mir.html"
                    else -> "book_most_trolley.html"
                }
                return MockResponse()
                    .setBody(File("src/test/fixtures/knigavuhe/$fixture").readText())
                    .setHeader("Content-Type", "text/html; charset=utf-8")
            }
        }
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun searchDerivesCardRefsWithSlugIdentities() {
        val results = runBlocking { handler.search("Мост троллей") }
        // Review finding 22: refs come from the cards (author links, Цикл
        // links, narrator markers, genre links) - slug identities, count 0
        // (unknown, never invented).
        val author = results.authors.firstOrNull { it.id == "terri-pratchett" }
        assertTrue("author ref derived", author != null)
        assertEquals("Терри Пратчетт", author!!.name)
        assertEquals(BookSource.KNIGAVUHE, author.source)
        assertEquals(0, author.count)
        assertTrue(results.series.any { it.id == "ploskijj-mir" && it.name == "Плоский мир" })
        assertTrue(results.narrators.any { it.id == "anastasija-boronos" })
        assertTrue(results.genres.any { it.id == "fantastika" })
    }

    @Test
    fun authorPageListsBooks() {
        val books = runBlocking {
            handler.booksFor(
                EntityRefTarget(EntityPageKind.AUTHOR, BookSource.KNIGAVUHE, "terri-pratchett", "Терри Пратчетт"),
            )
        }
        assertTrue(books.isNotEmpty())
        assertTrue(books.all { it.source == BookSource.KNIGAVUHE })
        assertTrue(books.all { it.language == "ru" })
        assertTrue(books.any { it.title.contains("Мост") || it.title.contains("цвет") || it.title.isNotEmpty() })
    }

    @Test
    fun seriesPageKeepsVerbatimPositionLabels() {
        val books = runBlocking {
            handler.booksFor(
                EntityRefTarget(EntityPageKind.SERIES, BookSource.KNIGAVUHE, "ploskijj-mir", "Плоский мир"),
            )
        }
        assertEquals(45, books.size) // 44 labelled + the unlabelled story collection
        val labelled = books.filter { it.seriesPosition != null }
        assertTrue(labelled.isNotEmpty())
        assertEquals("1.", labelled.first().seriesPosition)
        // Fractional labels stay verbatim (design 4: never coerced).
        assertTrue(books.any { it.seriesPosition == "4.1." })
        // Series identity comes from the target on series pages.
        assertTrue(books.all { it.seriesId == "ploskijj-mir" && it.seriesName == "Плоский мир" })
        // The unlabelled anthology keeps a null position: unknown order is
        // never invented.
        assertTrue(books.any { it.seriesPosition == null })
    }

    @Test
    fun narratorAndGenrePagesListBooks() {
        val narrators = runBlocking {
            handler.booksFor(
                EntityRefTarget(EntityPageKind.NARRATOR, BookSource.KNIGAVUHE, "anastasija-boronos", "Анастасия Боронос"),
            )
        }
        assertTrue(narrators.isNotEmpty())
        val genres = runBlocking {
            handler.booksFor(
                EntityRefTarget(EntityPageKind.GENRE, BookSource.KNIGAVUHE, "fantastika", "Фантастика и фэнтези"),
            )
        }
        assertTrue(genres.isNotEmpty())
    }

    @Test
    fun staticVocabularyIsCompleteAndCompatibleWithAkniga() {
        // Review finding 13: one canonical token (slug) form. The chip-union
        // dedupe collapses shared slugs into one chip; that is CORRECT only
        // when the shared slug means the same genre on both sites (the
        // federation then routes it to both sources, which both honour it).
        val kvBySlug = CatalogGenres.KNIGAVUHE_GENRES.toMap()
        val akBySlug = CatalogGenres.AKNINGA_SECTIONS.toMap()
        assertEquals(23, kvBySlug.size)
        for (slug in kvBySlug.keys.intersect(akBySlug.keys)) {
            assertEquals(
                "shared slug $slug must mean the same genre on both sites",
                akBySlug[slug], kvBySlug[slug],
            )
        }
        // Shared slugs are exactly the three identical Russian genre names.
        assertEquals(
            setOf("audiospektakli", "obuchenie", "raznoe"),
            kvBySlug.keys.intersect(akBySlug.keys),
        )
        // Labels are the site's own and unique within the vocabulary.
        assertEquals(kvBySlug.size, CatalogGenres.KNIGAVUHE_GENRES.map { it.second }.toSet().size)
    }
}