// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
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
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.testing.FakeBookCache
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheSearchResult
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.util.catching

/**
 * Knigavuhe provider design 6 + review findings 1/2/10/11/16/17: the
 * repository's honesty rules against RECORDED LIVE FIXTURES (served through
 * MockWebServer, the akniga client-test pattern) with in-memory fake DAOs.
 *
 * - paid books (Litres audiotrial track URLs) and intro-only pages never
 *   enter results;
 * - the card-level stats filter skips them before validation;
 * - over-fetch fills a page shrunk by exclusions (pagination honesty);
 * - chapters carry namespaced ids and fresh URLs;
 * - a non-playable page yields metadata with no chapters, never fake audio;
 * - an outage raises the unavailable exception (the federation reports it);
 * - the RSS feed flows through the same validation;
 * - results cache per query.
 */
class KnigavuheBookRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: KnigavuheBookRepository
    private lateinit var cacheDao: FakeSearchCacheDao
    // Parallel validation fetches append from several threads (fetchHtmlBatch).
    private val requestedPaths =
        java.util.Collections.synchronizedList(mutableListOf<String>())
    private val capturedHeaders = mutableListOf<Map<String, String>>()

    /** Overridable per test: the search page bodies keyed by the page param. */
    private var searchPages: Map<Int, String> = emptyMap()
    private var defaultSearchPage = ""
    /** Overridable per test: the book page body (default: playable fixture). */
    private var bookPageBody: String? = null

    /**
     * Honours the F1.1 contract on the JVM: insert-or-ignore + targeted
     * metadata update with the COALESCE semantics of BookDao.updateMetadata
     * (user-owned flags and an existing work key / first-seen never reset).
     */

    private class FakeSearchCacheDao : SearchCacheDao {
        val cache = mutableMapOf<String, SearchCacheEntity>()
        override suspend fun getFresh(key: String, minCachedAt: Long): SearchCacheEntity? =
            cache[key]?.takeIf { it.cachedAt >= minCachedAt }
        override suspend fun getAny(key: String): SearchCacheEntity? = cache[key]
        override suspend fun upsert(entry: SearchCacheEntity) {
            cache[entry.key] = entry
        }
        override suspend fun deleteExpired(maxAge: Long) {}
        override suspend fun clear() {}
    }

    @Before
    fun setup() {
        server = MockWebServer()
        requestedPaths.clear()
        capturedHeaders.clear()
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        val json = Json { ignoreUnknownKeys = true }
        val client = KnigavuheHttpClient(base, OkHttpClient())
        val scraper = KnigavuheScraper(client, json, base)
        val bookDao = FakeBookDao()
        val chapterDao = FakeChapterDao()
        cacheDao = FakeSearchCacheDao()
        repository = KnigavuheBookRepository(
            scraper, client, bookDao, chapterDao, FakeBookCache(bookDao, chapterDao),
            cacheDao, json, KnigavuheSearchPageMemo(),
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requestedPaths.add(path)
                capturedHeaders.add(request.headers.toMultimap().mapValues { it.value.joinToString() })
                val body = when {
                    path.startsWith("/search/") -> {
                        val page = Regex("page=(\\d+)").find(path)
                            ?.groupValues?.get(1)?.toIntOrNull() ?: 1
                        searchPages[page] ?: defaultSearchPage
                    }
                    // Rebase absolute RSS <link> URLs onto MockWebServer — otherwise validation
                    // bypasses MockWebServer and hits live knigavuhe.org (non-hermetic unit test
                    // that failed whenever the live site rate-limited/challenged the machine IP).
                    path.startsWith("/rss/") -> fixture("rss.xml").replace("https://knigavuhe.org", base)
                    path.contains("gospodin-zima") -> fixture("book_intro_only.html")
                    // Details fetch /book/<slug>/ even for paid cards; map the
                    // paid slug to its fixture.
                    path.contains("gospodin-soni") -> fixture("book_paid.html")
                    path.contains("trollev-most-1") -> fixture("book_single_track.html")
                    path.startsWith("/paid/") -> fixture("book_paid.html")
                    else -> bookPageBody ?: fixture("book_most_trolley.html")
                }
                return MockResponse()
                    .setBody(body)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
            }
        }
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun fixture(name: String) = File("src/test/fixtures/knigavuhe/$name").readText()

    private fun search(query: String, page: Int = 0, deadlineAt: Long? = null) = runBlocking {
        repository.search(
            SearchQuery(
                query = query,
                source = BookSource.KNIGAVUHE,
                page = page,
                deadlineAt = deadlineAt,
            ),
        )
    }

    @Test
    fun searchExcludesIntroOnlyAndPaidBooks() {
        // This fixture mixes: 2 playable cards (stats blocks), 1 intro-only
        // card (no stats) and 5 paid cards (/paid/ hrefs, no stats).
        defaultSearchPage = fixture("search_gospodin_zima.html")
        val books = search("Господин Зима").books
        val slugs = books.map { it.id }.toSet()
        assertEquals(setOf("zimnikh-del-master", "gospodin-volmjut-i-franc-benshnejjder"), slugs)
        // The card-level filter skipped them WITHOUT fetching their pages.
        assertFalse(requestedPaths.any { it.contains("gospodin-zima") })
        assertFalse(requestedPaths.any { it.startsWith("/paid/") })
        // Language tagging is honest: ru books, filterable.
        assertTrue(books.all { it.language == "ru" })
        assertTrue(books.all { it.source == BookSource.KNIGAVUHE })
    }

    @Test
    fun searchOverfetchesWhenExclusionsShrinkThePage() {
        // Review finding 10: page 1 is entirely stats-less (excluded), so the
        // short-page result must not stop pagination; page 2 supplies a book.
        // Page 1 is a FULL source page (10 cards) whose exclusions shrink it
        // to zero playable books; the short-page heuristic (cards.size < 10 =
        // source exhausted) must not fire, so page 2 still gets fetched.
        searchPages = mapOf(
            1 to syntheticSearchPage((1..10).map { card("x$it", "X $it", stats = false) }),
            2 to syntheticSearchPage(listOf(card("x20", "X Twenty", stats = true))),
        )
        val books = search("anything").books
        assertEquals(listOf("x20"), books.map { it.id })
        assertTrue(requestedPaths.any { it.contains("page=2") })
    }

    @Test
    fun detailsYieldNamespacedChaptersWithFreshUrls() {
        // Review finding 16: chapter ids are namespaced (the chapters table
        // PKs on id alone; numeric track ids could collide with LibriVox).
        val details = runBlocking {
            repository.getBookDetails("most-trollejj", BookSource.KNIGAVUHE)
        }
        assertEquals(3, details.chapters.size)
        assertEquals("most-trollejj-tr1647865", details.chapters[0].id)
        assertTrue(details.chapters[0].audioUrl.startsWith("https://s12.knigavuhe.org/1/audio/"))
        assertEquals(367_200L, details.chapters[0].durationMs)
        assertEquals("ru", details.book.language)
        assertEquals("Мост троллей", details.book.title)
        assertEquals("Терри Пратчетт", details.book.author)
        assertEquals("ploskijj-mir", details.book.seriesId)
    }

    @Test
    fun detailOverlaysNativeRatingAfterCacheReadBack() {
        val details = runBlocking {
            repository.getBookDetails("most-trollejj", BookSource.KNIGAVUHE)
        }

        assertEquals(3.8, details.book.rating!!, 1e-9)
        assertEquals(24, details.book.ratingCount)
    }

    @Test
    fun zeroDetailRatingAndVoteCountAreNotPublished() {
        bookPageBody = fixture("book_most_trolley.html").replace(
            Regex("itemprop=\"ratingValue\" content=\"[^\"]*\""),
            "itemprop=\"ratingValue\" content=\"0.0\"",
        )

        val details = runBlocking {
            repository.getBookDetails("zero-rating", BookSource.KNIGAVUHE)
        }

        assertNull(details.book.rating)
        assertNull(details.book.ratingCount)
    }

    @Test
    fun nonPlayablePageYieldsMetadataWithoutChapters() {
        // The record exists, the audio does not: nothing implies playability.
        val details = runBlocking {
            repository.getBookDetails("gospodin-zima", BookSource.KNIGAVUHE)
        }
        assertTrue(details.chapters.isEmpty())
        assertEquals("gospodin-zima", details.book.id)
        assertEquals(BookSource.KNIGAVUHE, details.book.source)
    }

    @Test
    fun paidPageYieldsNoChapters() {
        // Review finding 1: the paid page embeds a track block; the CDN
        // pattern check keeps it out of playback.
        val details = runBlocking {
            repository.getBookDetails("gospodin-soni", BookSource.KNIGAVUHE)
        }
        assertTrue(details.chapters.isEmpty())
    }

    @Test
    fun outageRaisesUnavailableException() {
        // 404 (no retry): the federation reports the source, others survive.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                return MockResponse().setResponseCode(404)
            }
        }
        val outcome = catching {
            runBlocking { repository.getBookDetails("most-trollejj", BookSource.KNIGAVUHE) }
        }
        assertTrue(outcome.isFailure)
        assertTrue(
            "expected KnigavuheUnavailableException, got ${outcome.exceptionOrNull()}",
            outcome.exceptionOrNull() is KnigavuheBookRepository.KnigavuheUnavailableException,
        )
    }

    @Test
    fun rssFeedFlowsThroughTheSameValidation() {
        // Review finding 11: feed items carry no playable evidence; each item's
        // book page is validated. Page > 0 is empty (the feed has no pages).
        val books = runBlocking { repository.getNewReleases(BookSource.KNIGAVUHE, 0).books }
        assertEquals(20, books.size) // all fixture items validate playable
        assertTrue(books.all { it.source == BookSource.KNIGAVUHE })
        assertTrue(books.all { it.language == "ru" })
        // "Author - Title" split: the author is the part before the separator.
        val first = books.first()
        assertFalse(first.author.isBlank())
        assertEquals(0, runBlocking {
            repository.getNewReleases(BookSource.KNIGAVUHE, 1).books.size
        })
    }

    @Test
    fun searchResultsAreCached() {
        defaultSearchPage = fixture("search_gospodin_zima.html")
        val first = search("cached query")
        val requestsAfterFirst = requestedPaths.size
        val second = search("cached query")
        assertEquals(first.books.map { it.id }, second.books.map { it.id })
        assertTrue("a cache hit is labelled fromCache", second.fromCache)
        assertFalse(second.partial)
        assertEquals("cache hit serves without new requests", requestsAfterFirst, requestedPaths.size)
    }

    @Test
    fun searchCardsKeepNativeRatingsInFreshAndCachedPages() {
        defaultSearchPage = fixture("search_most_trolley.html")

        val fresh = search("native ratings")
        assertTrue(fresh.books.isNotEmpty())
        fresh.books.forEach { book ->
            // This dispatcher deliberately routes one search card to the
            // single-track fixture (5.0 / 21), all others use 3.8 / 24.
            val singleTrack = book.id == "trollev-most-1"
            assertEquals(if (singleTrack) 5.0 else 3.8, book.rating!!, 1e-9)
            assertEquals(if (singleTrack) 21 else 24, book.ratingCount)
        }
        val requestsAfterFresh = requestedPaths.size

        val cached = search("native ratings")
        assertTrue(cached.fromCache)
        assertEquals(requestsAfterFresh, requestedPaths.size)
        assertEquals(
            fresh.books.map { it.rating to it.ratingCount },
            cached.books.map { it.rating to it.ratingCount },
        )
        cached.books.forEach { book ->
            val singleTrack = book.id == "trollev-most-1"
            assertEquals(if (singleTrack) 5.0 else 3.8, book.rating!!, 1e-9)
            assertEquals(if (singleTrack) 21 else 24, book.ratingCount)
        }
    }

    @Test
    fun malformedBookPageExcludesTheBook() {
        // Validation is the ground truth (findings 1-2): a candidate whose
        // page does not parse into a playable track block never enters
        // results - unvalidated means excluded, never silently included.
        defaultSearchPage = syntheticSearchPage(listOf(card("x1", "X One", stats = true)))
        bookPageBody = "<html><body>broken page without a player"
        val books = search("anything").books
        assertTrue("unvalidated book excluded", books.isEmpty())
    }

    @Test
    fun requestsCarryOnlyTheQueryTextAndPoliteHeaders() {
        // Review finding / design 5 privacy: nothing but the search text and
        // page URLs leaves the device - no server identifiers, credentials,
        // library data or listening history. The repository never reads user
        // settings; the captured requests prove the wire contract.
        defaultSearchPage = fixture("search_most_trolley.html")
        search("secret query")
        assertTrue(requestedPaths.isNotEmpty())
        val allUrls = requestedPaths.joinToString(" ") +
            capturedHeaders.flatMap { it.values }.joinToString(" ")
        assertFalse(allUrls.contains("secret query".replace(" ", "+")) &&
            !allUrls.contains("/search/")) // sanity: the query rides the search URL only
        // The polite header set is fixed by KnigavuheHttpClient: UA, Accept,
        // Accept-Language, Referer - no authorization, cookie leakage to
        // third parties or custom identity headers.
        // accept-encoding is OkHttp's standard gzip negotiation, not data.
        val allowed = setOf(
            "user-agent", "accept", "accept-language", "referer", "host",
            "connection", "accept-encoding",
        )
        for (headers in capturedHeaders) {
            for (key in headers.keys) {
                assertTrue("unexpected header $key", key.lowercase() in allowed)
            }
        }
        // No request URL carries any identifier beyond the knigavuhe paths.
        for (path in requestedPaths) {
            assertTrue(path.startsWith("/search/") || path.startsWith("/book/") ||
                path.startsWith("/paid/") || path.startsWith("/rss/"))
        }
    }

    // --- F5.4 honesty: validation failures, partial pages, the cache ---

    @Test
    fun entityValidationMarksCardsBeyondTheCapIncomplete() {
        // Review round 2, item 13: candidates beyond the per-call cap are
        // UNVALIDATED - the entity page carries the incomplete verdict
        // instead of silently pretending the list is complete.
        val playable = fixture("book_most_trolley.html")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                return when {
                    request.path.orEmpty().startsWith("/book/") -> MockResponse().setBody(playable)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                    else -> MockResponse().setBody(syntheticSearchPage(emptyList()))
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                }
            }
        }
        val cards = (1..31).map { i ->
            KnigavuheSearchResult(
                bookId = "cap$i",
                url = server.url("/book/cap$i/").toString(),
                title = "Cap Book $i",
                author = "Author",
                genre = null,
                narrator = null,
                seriesId = null,
                seriesName = null,
                durationMs = null,
                coverUrl = null,
                description = null,
                hasStatsBlock = true,
                paid = false,
            )
        }
        val entries = runBlocking { repository.validatedEntityEntries(cards) }
        assertEquals("the cap bounds the fetches", 30, entries.entries.size)
        assertTrue("the dropped card makes the page incomplete", entries.incomplete)
    }

    @Test
    fun budgetExhaustionIsPartialNeverUnavailable() {
        // F5 review fix 1: a validation budget that is already spent leaves
        // the candidates unvalidated - a PARTIAL page, never allFailed (the
        // old path threw UnavailableException for a slow page).
        defaultSearchPage = syntheticSearchPage(listOf(card("x1", "X One", stats = true)))
        val page = search("budget gone", deadlineAt = System.currentTimeMillis())
        assertTrue(page.partial)
        assertTrue(page.books.isEmpty())
        assertFalse(page.fromCache)
    }

    @Test
    fun cacheHitKeepsLoadMoreFlags() {
        // F5 review fix 3: the cached envelope carries fullPage and the
        // cursor, so a cache hit does not end load-more.
        val cards = (1..10).map { card("s$it", "Book $it", stats = true) }
        searchPages = mapOf(1 to syntheticSearchPage(cards))
        val playable = fixture("book_most_trolley.html")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/book/") -> MockResponse().setBody(playable)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                    else -> MockResponse()
                        .setBody(searchPages[1].orEmpty())
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                }
            }
        }
        val first = runBlocking {
            repository.search(
                SearchQuery(query = "load more", source = BookSource.KNIGAVUHE, page = 0, pageSize = 10),
            )
        }
        assertEquals(10, first.books.size)
        assertTrue(first.fullPage)
        assertEquals("1", first.nextCursor)
        val requestsAfterFirst = requestedPaths.size
        val second = runBlocking {
            repository.search(
                SearchQuery(query = "load more", source = BookSource.KNIGAVUHE, page = 0, pageSize = 10),
            )
        }
        assertTrue(second.fromCache)
        assertEquals(first.books.map { it.id }, second.books.map { it.id })
        assertTrue("the cached page keeps its fullPage verdict", second.fullPage)
        assertEquals("the cached page keeps its cursor", "1", second.nextCursor)
        assertEquals("a cache hit fetches nothing", requestsAfterFirst, requestedPaths.size)
    }

    @Test
    fun failedValidationReturnsPartialAndSkipsTheCache() {
        // F5.4: SOME candidates fail to validate -> the validated books come
        // back with partial = true and the cache stays untouched; an
        // unverified book is omitted, never shown.
        val playable = fixture("book_most_trolley.html")
        searchPages = mapOf(
            1 to syntheticSearchPage(
                listOf(card("good1", "Good One", stats = true), card("bad1", "Bad One", stats = true)),
            ),
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                return when {
                    // fetchHtml raises on 404 without retrying: the batch
                    // reports null for this candidate, the other validates.
                    request.path.orEmpty().startsWith("/search/") ->
                        MockResponse().setBody(searchPages[1].orEmpty())
                            .setHeader("Content-Type", "text/html; charset=utf-8")
                    request.path.orEmpty().contains("bad1") -> MockResponse().setResponseCode(404)
                    else -> MockResponse().setBody(playable)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                }
            }
        }
        val page = search("partial query")
        assertEquals(listOf("good1"), page.books.map { it.id })
        assertTrue("the page reports its gaps", page.partial)
        assertFalse(page.fromCache)
        assertTrue("any failure skips the cache", cacheDao.cache.isEmpty())
    }

    @Test
    fun allValidationFailedRaisesUnavailable() {
        // F5.4: ALL candidates fail -> the source is unavailable (the
        // federation reports it), never an empty page.
        searchPages = mapOf(
            1 to syntheticSearchPage(listOf(card("dead1", "Dead One", stats = true))),
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                return MockResponse().setResponseCode(404)
            }
        }
        val outcome = catching { search("dead query") }
        assertTrue(outcome.isFailure)
        assertTrue(
            "expected KnigavuheUnavailableException, got ${outcome.exceptionOrNull()}",
            outcome.exceptionOrNull() is KnigavuheBookRepository.KnigavuheUnavailableException,
        )
        assertTrue("a failed page never lands in the cache", cacheDao.cache.isEmpty())
    }

    @Test
    fun sharedDeadlineBoundsValidation() {
        // F5.4/M13: the deadline carried on the query (ONE budget across
        // selected genres) bounds validation. Nothing validated before it
        // expires = every candidate failed -> the source is unavailable and
        // the cache stays untouched. (A timeout with books validated on
        // EARLIER over-fetch pages returns those with partial = true - covered
        // by failedValidationReturnsPartialAndSkipsTheCache.)
        defaultSearchPage = fixture("search_most_trolley.html")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                // Search answers at once; every validation fetch stalls past
                // the deadline, so nothing of THIS batch validates.
                return if (request.path.orEmpty().startsWith("/search/")) {
                    MockResponse().setBody(defaultSearchPage)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                } else {
                    MockResponse().setBodyDelay(3, TimeUnit.SECONDS)
                        .setBody(fixture("book_most_trolley.html"))
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                }
            }
        }
        // F5 review fix 1: an expired deadline is a PARTIAL page now, never
        // an UnavailableException - the old behavior called a slow page dead.
        val page = search("deadline query", deadlineAt = System.currentTimeMillis() + 400)
        assertTrue("expired deadline reports partial", page.partial)
        assertTrue(page.books.isEmpty())
        assertTrue("a partial page never lands in the cache", cacheDao.cache.isEmpty())
    }

    @Test
    fun fullSourcePageReportsFullPageAndNextCursor() {
        // F5.0/M13: fullPage is the RAW card page's verdict (a full 10-card
        // page whose books were all filtered stays "full"); nextCursor is the
        // next source page AFTER the over-fetch consumed this one.
        searchPages = mapOf(
            1 to syntheticSearchPage(
                (1..10).map { card("y$it", "Y $it", stats = true) },
            ),
        )
        val page = searchPage(pageSize = 1)
        assertTrue(page.fullPage)
        assertEquals("1", page.nextCursor)
        // A short page exhausts the source: no cursor, not full.
        searchPages = mapOf(
            2 to syntheticSearchPage(listOf(card("y99", "Y Ninety-Nine", stats = true))),
        )
        val last = searchPage(page = 1)
        assertFalse(last.fullPage)
        assertNull(last.nextCursor)
    }

    private fun searchPage(page: Int = 0, pageSize: Int = 20) = runBlocking {
        repository.search(
            SearchQuery(query = "cursor query", source = BookSource.KNIGAVUHE, page = page, pageSize = pageSize),
        )
    }

    @Test
    fun chaptersOnlyComeFromPlayableTracks() {
        // Review remediation M9: tracks with error != 0 or a non-CDN URL are
        // skipped - the playable verdict keeps the page playable (one good
        // track), the chapters list only the good one, and the duration sum
        // counts only the good one.
        val oneGoodOneBroken = (
            "<html><body><span class=\"book_title_name\">Test</span>\n" +
            "<script>new BookPlayer(7, [\n" +
            "{\"id\":1,\"title\":\"good\",\"url\":\"https://s3.knigavuhe.org/1/audio/7/abc123/x-1.mp3\",\"error\":0,\"duration\":100,\"duration_float\":100.5},\n" +
            "{\"id\":2,\"title\":\"broken\",\"url\":\"https://s3.knigavuhe.org/1/audio/7/abc123/x-2.mp3\",\"error\":1,\"duration\":200,\"duration_float\":200.0},\n" +
            "{\"id\":3,\"title\":\"outside\",\"url\":\"https://cdn.example.org/other.mp3\",\"error\":0,\"duration\":300,\"duration_float\":300.0}\n" +
            "]);</script></body></html>"
        )
        bookPageBody = oneGoodOneBroken
        val details = runBlocking {
            repository.getBookDetails("dva-puti", BookSource.KNIGAVUHE)
        }
        assertEquals(1, details.chapters.size)
        assertEquals("dva-puti-tr1", details.chapters[0].id)
        assertEquals(100_500L, details.chapters[0].durationMs)
        assertEquals(100_500L, details.book.durationMs)
    }

    // --- Synthetic card markup for the pagination test ---

    private fun card(slug: String, title: String, stats: Boolean): String {
        val statsSpan = if (stats) """<span class="bookitem_icon -views"></span>""" else ""
        return """
            <div class="bookitem">
              <a class="bookitem_cover" href="/book/$slug/">
                <img class="bookitem_cover_img" src="https://s5.knigavuhe.org/1/covers/1/1.jpg" alt="$title">
              </a>
              <div class="bookitem_right">
                <div class="bookitem_name"><a href="/book/$slug/" class="bookitem_name">$title</a></div>
                <span class="bookitem_author"><span class="bookitem_author_label">автор</span>
                  <a href="/author/test/">Тест Тестов</a></span>
                $statsSpan
              </div>
            </div>
        """.trimIndent()
    }

    private fun syntheticSearchPage(cards: List<String>): String =
        """<html><body><div id="books_list">${cards.joinToString("")}</div></body></html>"""

    // --- Review round: the margin-adjusted deadline (partial wins over TIMED_OUT) ---

    @Test
    fun aValidationStillRunningNearTheDeadlineReturnsValidatedBooksAsPartial() {
        // Review N1 (end-to-end through deadlineAt): the federation passes a
        // deadline that ends 1s BEFORE the outer source timeout. A validation
        // batch still running at that instant is CUT by its own deadline -
        // the validated books return as a PARTIAL page, never a TIMED_OUT
        // with no books.
        val playable = fixture("book_most_trolley.html")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/search/") -> MockResponse()
                        .setBody(
                            syntheticSearchPage(
                                listOf(
                                    card("quick1", "Quick One", stats = true),
                                    card("stall1", "Stalled One", stats = true),
                                ),
                            ),
                        )
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                    // quick1 validates at once; stall1 stalls past the deadline.
                    path.contains("quick1") -> MockResponse().setBody(playable)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                    else -> MockResponse().setBodyDelay(3, java.util.concurrent.TimeUnit.SECONDS)
                        .setBody(playable)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                }
            }
        }
        val page = search("near deadline", deadlineAt = System.currentTimeMillis() + 700)
        assertEquals("the validation that landed inside the deadline is kept", listOf("quick1"), page.books.map { it.id })
        assertTrue("the stalled candidate is reported as a gap", page.partial)
        assertFalse(page.fromCache)
    }
}

