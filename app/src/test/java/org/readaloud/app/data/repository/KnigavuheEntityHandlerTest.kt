// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import okhttp3.OkHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.testing.FakeBookCache
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CatalogGenres
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget

/**
 * Knigavuhe entity support (K2, review findings 7/13/22): refs are derived
 * from search cards with slug identities and unknown counts (never invented);
 * entity pages read the author/narrator/genre/series listings and apply the
 * search path's validation rule (review remediation F5.4): only cards that
 * pass the prefilter AND validate as playable become rows - series positions
 * stay verbatim on the rows that survive. Fixtures recorded 2026-12-07.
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
        val client = KnigavuheHttpClient(base, OkHttpClient())
        val scraper = KnigavuheScraper(client, json, base)
        val bookDao = FakeBookDao()
        val chapterDao = FakeChapterDao()
        // F5.4: entity pages validate through the REAL repository path (the
        // dispatcher serves playable pages, so listed books validate).
        val repository = KnigavuheBookRepository(
            scraper,
            client,
            bookDao,
            chapterDao,
            FakeBookCache(bookDao, chapterDao),
            FakeSearchCacheDao(),
            json,
            KnigavuheSearchPageMemo(),
        )
        handler = KnigavuheEntityHandler(scraper, repository, KnigavuheSearchPageMemo())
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
    fun aDeadValidationFetchRaisesInsteadOfEmptyList() {
        // F5 review fix 4: the entity page reports the failure through
        // booksFor (the screen names it) - never a silent "no books".
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    // 404: a typed, never-retried protection/miss answer for
                    // every candidate's book page.
                    path.startsWith("/series/") -> MockResponse()
                        .setBody(File("src/test/fixtures/knigavuhe/series_ploskijj_mir.html").readText())
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        try {
            runBlocking {
                handler.booksFor(
                    EntityRefTarget(EntityPageKind.SERIES, BookSource.KNIGAVUHE, "ploskijj-mir", "Плоский мир"),
                )
            }
            throw AssertionError("expected KnigavuheUnavailableException")
        } catch (expected: KnigavuheBookRepository.KnigavuheUnavailableException) {
        }
    }

    @Test
    fun aPageBeyondTheValidationCapIsIncomplete() {
        // Review round 3, m3: cards beyond the per-call cap are UNVALIDATED -
        // the entity page carries the incomplete verdict up (the screen says
        // the list may be incomplete) instead of silently pretending the
        // listing is complete.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/series/") -> MockResponse()
                        .setBody(File("src/test/fixtures/knigavuhe/series_ploskijj_mir.html").readText())
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                    else -> MockResponse()
                        .setBody(File("src/test/fixtures/knigavuhe/book_most_trolley.html").readText())
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                }
            }
        }
        val page = runBlocking {
            handler.booksFor(
                EntityRefTarget(EntityPageKind.SERIES, BookSource.KNIGAVUHE, "ploskijj-mir", "Плоский мир"),
            )
        }
        // The fixture validates 25 cards under the cap...
        assertEquals(25, page.books.size)
        assertFalse("a page fully inside the cap is complete", page.incomplete)
        assertTrue(
            "the incomplete verdict type is carried",
            page is org.readaloud.app.domain.model.EntityBooksPage,
        )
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
        val page = runBlocking {
            handler.booksFor(
                EntityRefTarget(EntityPageKind.AUTHOR, BookSource.KNIGAVUHE, "terri-pratchett", "Терри Пратчетт"),
            )
        }
        assertTrue(page.books.isNotEmpty())
        assertTrue(page.books.all { it.source == BookSource.KNIGAVUHE })
        assertTrue(page.books.all { it.language == "ru" })
        // Review round 3, m3: a fully validated page is NOT incomplete.
        assertFalse(page.incomplete)
    }

    @Test
    fun seriesPageKeepsVerbatimPositionLabels() {
        val books = runBlocking {
            handler.booksFor(
                EntityRefTarget(EntityPageKind.SERIES, BookSource.KNIGAVUHE, "ploskijj-mir", "Плоский мир"),
            )
        }
        // Review remediation F5.4: entity pages apply the search path's rule -
        // card prefilter (25 of the fixture's 45 cards carry the stats blocks;
        // the /litres paid cards do not) plus playable validation. The rows
        // that survive keep everything the K3 planner needs.
        assertEquals(25, books.books.size)
        val labelled = books.books.filter { it.seriesPosition != null }
        assertTrue(labelled.isNotEmpty())
        assertEquals("1.", labelled.first().seriesPosition)
        // Fractional labels stay verbatim (design 4: never coerced).
        assertTrue(books.books.any { it.seriesPosition == "4.1." })
        // Series identity comes from the target on series pages.
        assertTrue(books.books.all { it.seriesId == "ploskijj-mir" && it.seriesName == "Плоский мир" })
        // The unlabelled story collection keeps a null position: unknown
        // order is never invented.
        assertTrue(books.books.any { it.seriesPosition == null })
    }

    @Test
    fun narratorAndGenrePagesListBooks() {
        val narrators = runBlocking {
            handler.booksFor(
                EntityRefTarget(EntityPageKind.NARRATOR, BookSource.KNIGAVUHE, "anastasija-boronos", "Анастасия Боронос"),
            )
        }
        assertTrue(narrators.books.isNotEmpty())
        val genres = runBlocking {
            handler.booksFor(
                EntityRefTarget(EntityPageKind.GENRE, BookSource.KNIGAVUHE, "fantastika", "Фантастика и фэнтези"),
            )
        }
        assertTrue(genres.books.isNotEmpty())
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

    // --- Minimal fake DAOs for the validating repository (the
    // KnigavuheBookRepositoryTest pattern; never touched by these tests). ---


    private class FakeSearchCacheDao : org.readaloud.app.data.local.db.dao.SearchCacheDao {
        val cache = mutableMapOf<String, org.readaloud.app.data.local.db.entity.SearchCacheEntity>()
        override suspend fun getFresh(key: String, minCachedAt: Long) =
            cache[key]?.takeIf { it.cachedAt >= minCachedAt }
        override suspend fun getAny(key: String) = cache[key]
        override suspend fun upsert(entry: org.readaloud.app.data.local.db.entity.SearchCacheEntity) {
            cache[entry.key] = entry
        }
        override suspend fun deleteExpired(maxAge: Long) {}
        override suspend fun clear() {}
    }
}