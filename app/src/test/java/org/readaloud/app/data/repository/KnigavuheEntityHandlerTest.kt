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
        val client = KnigavuheHttpClient(base)
        val scraper = KnigavuheScraper(client, json, base)
        // F5.4: entity pages validate through the REAL repository path (the
        // dispatcher serves playable pages, so listed books validate).
        val repository = KnigavuheBookRepository(
            scraper,
            client,
            FakeBookDao(),
            FakeChapterDao(),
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
        // Review remediation F5.4: entity pages apply the search path's rule -
        // card prefilter (25 of the fixture's 45 cards carry the stats blocks;
        // the /litres paid cards do not) plus playable validation. The rows
        // that survive keep everything the K3 planner needs.
        assertEquals(25, books.size)
        val labelled = books.filter { it.seriesPosition != null }
        assertTrue(labelled.isNotEmpty())
        assertEquals("1.", labelled.first().seriesPosition)
        // Fractional labels stay verbatim (design 4: never coerced).
        assertTrue(books.any { it.seriesPosition == "4.1." })
        // Series identity comes from the target on series pages.
        assertTrue(books.all { it.seriesId == "ploskijj-mir" && it.seriesName == "Плоский мир" })
        // The unlabelled story collection keeps a null position: unknown
        // order is never invented.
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

    // --- Minimal fake DAOs for the validating repository (the
    // KnigavuheBookRepositoryTest pattern; never touched by these tests). ---

    private class FakeBookDao : org.readaloud.app.data.local.db.dao.BookDao {
        val books = mutableMapOf<String, org.readaloud.app.data.local.db.entity.BookEntity>()
        override suspend fun upsert(book: org.readaloud.app.data.local.db.entity.BookEntity) {
            books["${book.source}:${book.id}"] = book
        }
        override suspend fun getById(bookId: String, source: String) = books["$source:$bookId"]
        override fun observeBookmarks(): kotlinx.coroutines.flow.Flow<List<org.readaloud.app.data.local.db.entity.BookEntity>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun setBookmarked(bookId: String, source: String, bookmarked: Boolean) {}
        override suspend fun touchLastPlayed(bookId: String, source: String, timestamp: Long) {}
        override suspend fun setPinned(bookId: String, source: String, pinned: Boolean) {}
        override suspend fun delete(bookId: String, source: String) {}
        override fun observeBookmarkCount(): kotlinx.coroutines.flow.Flow<Int> = kotlinx.coroutines.flow.flowOf(0)
    }

    private class FakeChapterDao : org.readaloud.app.data.local.db.dao.ChapterDao {
        val chapters = mutableListOf<org.readaloud.app.data.local.db.entity.ChapterEntity>()
        override suspend fun upsertAll(chapters: List<org.readaloud.app.data.local.db.entity.ChapterEntity>) {
            this.chapters.removeAll { c -> chapters.any { it.id == c.id && it.bookSource == c.bookSource } }
            this.chapters.addAll(chapters)
        }
        override fun observeChapters(bookId: String, source: String) =
            kotlinx.coroutines.flow.flowOf(chapters.filter { it.bookId == bookId && it.bookSource == source })
        override suspend fun getChapters(bookId: String, source: String) =
            chapters.filter { it.bookId == bookId && it.bookSource == source }
        override suspend fun getChapter(chapterId: String) = chapters.firstOrNull { it.id == chapterId }
        override suspend fun updateDownloadStatus(chapterId: String, downloaded: Boolean, localPath: String?, timestamp: Long) {}
        override suspend fun updateAudioUrl(chapterId: String, audioUrl: String, resolvedAt: Long) {}
        override suspend fun countDownloaded(bookId: String, source: String) = 0
        override suspend fun deleteForBook(bookId: String, source: String) {}
        override fun observeAllDownloaded() = kotlinx.coroutines.flow.flowOf(emptyList<org.readaloud.app.data.local.db.entity.ChapterEntity>())
        override fun observeAllChapters() = kotlinx.coroutines.flow.flowOf(chapters)
        override fun observeBooksWithDownloads() = kotlinx.coroutines.flow.flowOf(emptyList<org.readaloud.app.data.local.db.entity.BookEntity>())
    }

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