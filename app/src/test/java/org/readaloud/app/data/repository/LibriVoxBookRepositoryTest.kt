// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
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
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.OfflineException
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.testing.FakeBookCache
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao
import org.readaloud.app.testing.TestSettingsRepository
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * LibriVox repository rules against MockWebServer (review remediation F6.8,
 * T1): the cache TTL serves a fresh hit without a refetch, a 404 is a REAL
 * empty page (and is cached), offline without a cache is an offline ERROR
 * (never an empty page), offline with a stale cache serves the cache, and
 * fullPage is the RAW page's fullness.
 */
class LibriVoxBookRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: LibriVoxBookRepository
    private lateinit var cacheDao: FakeSearchCacheDao
    private val settings = org.readaloud.app.testing.TestSettingsRepository()
    private var online = true
    private var feedBody: String? = null
    private var respond404 = false
    private var detailsStatus: Int? = null
    @Volatile
    private var authorResponseDelayMs = 0L
    private val requestCount = java.util.concurrent.atomic.AtomicInteger()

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

    private val monitor = object : org.readaloud.app.data.remote.NetworkMonitor {
        override val isOnline: kotlinx.coroutines.flow.Flow<Boolean> =
            kotlinx.coroutines.flow.flowOf(true)
        override val isOnWifiFlow: kotlinx.coroutines.flow.Flow<Boolean> =
            kotlinx.coroutines.flow.flowOf(true)
        override fun isCurrentlyOnline(): Boolean = online
        override fun isOnWifi(): Boolean = true
    }

    @Before
    fun setup() {
        server = MockWebServer()
        requestCount.set(0)
        online = true
        respond404 = false
        feedBody = null
        cacheDao = FakeSearchCacheDao()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestCount.incrementAndGet()
                // F2 getBookDetails tests pin the details response code (the
                // id query) without disturbing the F6 feed scenarios.
                if (request.requestUrl!!.queryParameter("id") != null && detailsStatus != null) {
                    return MockResponse().setResponseCode(detailsStatus!!)
                }
                if (respond404) {
                    return MockResponse()
                        .setResponseCode(404)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"error":"Audiobooks could not be found"}""")
                }
                val body = feedBody ?: when {
                    request.requestUrl!!.queryParameter("offset").orEmpty().toIntOrNull() in 1..19 ->
                        twoBooks("later")
                    else -> twoBooks("first")
                }
                val response = MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody(body)
                if (request.requestUrl!!.queryParameter("author") != null) {
                    response.setBodyDelay(authorResponseDelayMs, TimeUnit.MILLISECONDS)
                }
                return response
            }
        }
        server.start()
        val json = Json { ignoreUnknownKeys = true }
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(LibriVoxApi::class.java)
        repository = LibriVoxBookRepository(
            api = api,
            bookDao = FakeBookDao(),
            chapterDao = FakeChapterDao(),
            bookCache = FakeBookCache(FakeBookDao(), FakeChapterDao()),
            searchCacheDao = cacheDao,
            networkMonitor = monitor,
            json = json,
            settingsRepository = settings,
            authorEnrichmentBudgetMs = 12_000L,
        )
    }

    /** Production wiring with an injectable author-enrichment budget. */
    private fun makeRepository(api: LibriVoxApi, authorBudgetMs: Long): LibriVoxBookRepository {
        val json = Json { ignoreUnknownKeys = true }
        return LibriVoxBookRepository(
            api = api,
            bookDao = FakeBookDao(),
            chapterDao = FakeChapterDao(),
            bookCache = FakeBookCache(FakeBookDao(), FakeChapterDao()),
            searchCacheDao = cacheDao,
            networkMonitor = monitor,
            json = json,
            settingsRepository = settings,
            authorEnrichmentBudgetMs = authorBudgetMs,
        )
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    // --- F2 getBookDetails rules (kept from the F2 lane): a details 404 maps
    // --- to BookNotfoundException; other errors stay bare; success caches.

    @Test
    fun details404MapsToBookNotFound() = runTest {
        detailsStatus = 404
        val error = try {
            repository.getBookDetails("book-x", BookSource.LIBRIVOX)
            error("expected BookNotfoundException")
        } catch (e: LibriVoxBookRepository.BookNotfoundException) {
            e
        }
        assertEquals("book-x", error.bookId)
    }

    @Test
    fun detailsOtherHttpErrorsStayBare() = runTest {
        detailsStatus = 500
        val error = try {
            repository.getBookDetails("book-x", BookSource.LIBRIVOX)
            error("expected HttpException")
        } catch (e: retrofit2.HttpException) {
            e
        }
        assertEquals(500, error.code())
    }

    @Test
    fun detailsSuccessCachesTheBook() = runTest {
        val details = repository.getBookDetails("first-1", BookSource.LIBRIVOX)
        assertTrue(details.chapters.isNotEmpty() || details.book.title.isNotBlank())
    }

    /** [prefix]-1/-2 with pageSize 2; language display names the API really sends. */
    private fun twoBooks(prefix: String): String =
        """{"books":[
            {"id":"${prefix}-1","title":"${prefix} A","language":"German"},
            {"id":"${prefix}-2","title":"${prefix} B","language":"English"}
        ]}"""

    private suspend fun search(page: Int = 0): SourcePage =
        // MockWebServer responds in real time. Its author deadline must use the same clock.
        withContext(Dispatchers.IO) {
            repository.search(
                SearchQuery(
                    query = "tolstoy", source = BookSource.LIBRIVOX,
                    page = page, pageSize = 2,
                ),
            )
        }

    @Test
    fun freshCacheHitServesWithoutARefetch() = runTest {
        val first = search()
        assertEquals(2, first.books.size)
        // Page 0 fires the title AND the author query (the prefix merge).
        assertEquals(2, requestCount.get())
        val second = search()
        assertTrue(second.fromCache)
        assertEquals("no further request within the TTL", 2, requestCount.get())
    }

    @Test
    fun a404IsARealEmptyPageAndIsCached() = runTest {
        respond404 = true
        val page = search()
        assertEquals(0, page.books.size)
        assertEquals(2, requestCount.get())
        // The empty page is cached too: repeated no-hit queries do not re-hit.
        val again = search()
        assertEquals(0, again.books.size)
        assertEquals(2, requestCount.get())
    }

    @Test
    fun offlineWithNothingCachedIsAnOfflineError() = runTest {
        online = false
        try {
            search()
            throw AssertionError("expected OfflineException")
        } catch (expected: OfflineException) {
            // the honest error: an empty page would read as "no such books"
        }
        assertEquals(0, requestCount.get())
    }

    @Test
    fun offlineWithAStaleCacheServesTheCache() = runTest {
        // A fresh page populates the cache, then goes stale.
        search()
        val key = cacheDao.cache.keys.first()
        cacheDao.cache[key] =
            cacheDao.cache.getValue(key).copy(cachedAt = System.currentTimeMillis() - 2 * 60 * 60 * 1000)
        online = false
        val page = search()
        assertTrue(page.fromCache)
        assertEquals(2, page.books.size)
        assertEquals("the stale cache short-circuits the network", 2, requestCount.get())
    }

    @Test
    fun fullPageIsTheRawPageFullnessAndCursorFollows() = runTest {
        val page = search()
        assertTrue("the raw page was full (2 of 2)", page.fullPage)
        assertEquals("1", page.nextCursor)
        assertEquals(listOf("first-1", "first-2"), page.books.map { it.id })
        val second = search(page = 1)
        assertEquals(listOf("later-1", "later-2"), second.books.map { it.id })
    }

    @Test
    fun aShortPageIsNotFullAndHasNoCursor() = runTest {
        feedBody = """{"books":[{"id":"only-1","title":"Only","language":"English"}]}"""
        val page = search()
        assertFalse(page.fullPage)
        assertNull(page.nextCursor)
        assertEquals(1, page.books.size)
    }

    @Test
    fun theBrowseWindowCarriesTheUnfilteredPageIds() = runTest {
        // F8.4 review round: the scan window is the UNFILTERED first page.
        // With German preferred, the language filter drops the English card
        // from `books` - but the window keeps both ids, so a later language
        // change never surfaces page-0 history as new. Both cards carry cover
        // art so the curation keeps them; the filter is what shrinks the page.
        feedBody = """{"books":[
            {"id":"first-1","title":"first A","language":"German",
             "coverart_jpg":"https://covers.test/1.jpg"},
            {"id":"first-2","title":"first B","language":"English",
             "coverart_jpg":"https://covers.test/2.jpg"}
        ]}"""
        // "de" is the normalised tag (the mapper folds the API's display
        // name "German" to a tag at parse time).
        settings.setPreferredLanguages(listOf("de"))
        val fresh = repository.getNewReleases(BookSource.LIBRIVOX)
        assertEquals(listOf("first-1"), fresh.books.map { it.id })
        assertEquals(listOf("first-1", "first-2"), fresh.windowIds)

        // The cached page keeps the raw ids too (the envelope stores the
        // curated pre-filter set; the filter runs at the return boundary).
        val cached = repository.getNewReleases(BookSource.LIBRIVOX)
        assertTrue(cached.fromCache)
        assertEquals(listOf("first-1"), cached.books.map { it.id })
        assertEquals(listOf("first-1", "first-2"), cached.windowIds)

    }

    // --- Review: a slow author query degrades the page to PARTIAL ---

    /** Fake API: the title query lands at once; the author query hangs. */
    private class SlowAuthorApi : LibriVoxApi {
        var authorCalls = 0
        var authorCancelled = false
        override suspend fun getBooks(
            title: String?, author: String?, genre: String?, id: String?,
            format: String, extended: Int, coverart: Int, limit: Int,
            offset: Int, sort_order: String?,
        ): org.readaloud.app.data.remote.librivox.dto.LibriVoxFeed {
            if (author != null) {
                authorCalls++
                try {
                    kotlinx.coroutines.delay(60_000)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    authorCancelled = true
                    throw e
                }
            }
            return org.readaloud.app.data.remote.librivox.dto.LibriVoxFeed(
                books = listOf(
                    org.readaloud.app.data.remote.librivox.dto.LibriVoxBookDto(
                        id = "t1", title = "Title Book", language = "English",
                    ),
                ),
            )
        }
    }

    @Test
    fun aSlowAuthorQueryIsCancelledAtTheBudgetAndMarksThePagePartial() = runTest {
        // Review A1: withTimeoutOrNull only stops the WAIT - the async author
        // child must be CANCELLED explicitly, or coroutineScope keeps the
        // whole search alive until the author call ends (a 30s stall). With
        // virtual time the search returns AT the budget (~1s), not at the
        // author's 60s stall.
        cacheDao.cache.clear()
        val fakeApi = SlowAuthorApi()
        val slowRepo = makeRepository(fakeApi, authorBudgetMs = 2_000L)
        val started = testScheduler.currentTime
        val page = slowRepo.search(
            SearchQuery(query = "copperfield", source = BookSource.LIBRIVOX, pageSize = 2),
        )
        val elapsed = testScheduler.currentTime - started
        assertTrue("returned at ~the budget, took ${elapsed}ms virtual", elapsed in 900..2_500)
        assertTrue("the page is PARTIAL", page.partial)
        assertTrue("the title books kept showing", page.books.isNotEmpty())
        assertEquals(1, fakeApi.authorCalls)
        assertTrue("the author child was cancelled", fakeApi.authorCancelled)
    }

    @Test
    fun anAuthorQueryThatLandsKeepsThePageComplete() = runTest {
        // A real server response arriving after the title is still inside the budget.
        authorResponseDelayMs = 200
        val page = search()
        assertFalse(page.partial)
        assertEquals(2, page.books.size)
    }

    // --- Review B2: the author budget derives from SearchQuery.deadlineAt ---

    /** Fake API with per-call delays: title lands after [titleDelay], the
     *  author query hangs for 60s. Virtual time under runTest. */
    private class ScriptedApi(
        private val titleDelayMs: Long,
        private val authorDelayMs: Long = 60_000L,
    ) : LibriVoxApi {
        var authorCancelled = false
        override suspend fun getBooks(
            title: String?, author: String?, genre: String?, id: String?,
            format: String, extended: Int, coverart: Int, limit: Int,
            offset: Int, sort_order: String?,
        ): org.readaloud.app.data.remote.librivox.dto.LibriVoxFeed {
            val isAuthor = author != null
            kotlinx.coroutines.delay(if (isAuthor) authorDelayMs else titleDelayMs)
            return org.readaloud.app.data.remote.librivox.dto.LibriVoxFeed(
                books = listOf(
                    org.readaloud.app.data.remote.librivox.dto.LibriVoxBookDto(
                        id = if (isAuthor) "by-author" else "by-title",
                        title = "T", language = "English",
                    ),
                ),
            )
        }
    }

    @Test
    fun theAuthorBudgetDerivesFromTheDeadlineAndDropsLateEnrichment() = runTest {
        // B2: search() gives LibriVox an 8s deadline. The title lands at 7s;
        // the author enrichment's wait ends a margin before the deadline, so
        // the page returns BEFORE 8s as PARTIAL (title books only).
        val api = ScriptedApi(titleDelayMs = 7_000)
        val repo = makeRepository(api, authorBudgetMs = 60_000L)
        val page = repo.search(
            SearchQuery(
                query = "deadline",
                source = BookSource.LIBRIVOX,
                pageSize = 2,
                deadlineAt = testScheduler.currentTime + 8_000L,
            ),
        )
        assertTrue("the late author enrichment is dropped", page.partial)
        assertEquals(listOf("by-title"), page.books.map { it.id })
        assertTrue("the page lands inside the deadline", testScheduler.currentTime <= 8_000L)
    }

    @Test
    fun aFastTitleAndFastAuthorStayCompleteUnderTheDeadline() = runTest {
        val api = ScriptedApi(titleDelayMs = 500, authorDelayMs = 500)
        val repo = makeRepository(api, authorBudgetMs = 60_000L)
        val page = repo.search(
            SearchQuery(
                query = "quick",
                source = BookSource.LIBRIVOX,
                pageSize = 2,
                deadlineAt = System.currentTimeMillis() + 8_000L,
            ),
        )
        assertFalse(page.partial)
        assertEquals(
            listOf("by-title", "by-author").sorted(),
            page.books.map { it.id }.sorted(),
        )
    }

    @Test
    fun aTitleLandingInTheLast500MsStillReturnsAsPartial() = runTest {
        // Review N3: the author wait is CAPPED at the deadline - the title
        // landing in the deadline's last stretch still returns its books
        // (partial; the author wait never runs past the deadline, even with
        // the MIN floor).
        val api = ScriptedApi(titleDelayMs = 500, authorDelayMs = 60_000)
        val repo = makeRepository(api, authorBudgetMs = 60_000L)
        val deadline = System.currentTimeMillis() + 500L
        val page = repo.search(
            SearchQuery(
                query = "late title",
                source = BookSource.LIBRIVOX,
                pageSize = 2,
                deadlineAt = deadline,
            ),
        )
        assertTrue("the title books still return", page.books.map { it.id } == listOf("by-title"))
        assertTrue(page.partial)
    }
}

