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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import okhttp3.OkHttpClient
import org.readaloud.app.testing.FakeBookCache
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao
import org.readaloud.app.data.remote.akniga.AknigaCrypto
import org.readaloud.app.data.remote.akniga.AknigaHttpClient
import org.readaloud.app.data.remote.akniga.AknigaScraper
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.util.catching

/**
 * akniga repository tests (review remediation F5.0, F5.3, F5.7, M11) against
 * RECORDED LIVE FIXTURES served through MockWebServer (the Knigavuhe
 * repository-test pattern), with in-memory fake DAOs:
 *
 * - the SourcePage contract: a failed fetch THROWS (never a cached empty
 *   page), a fresh page reports raw fullPage + cursor, a cache hit reports
 *   fromCache;
 * - first-open metadata (M11): a book with no cached row fetches JSON-LD
 *   metadata from bookData.bookUrl, not only on the second open;
 * - a null audio URL raises the unavailable exception (browser fallback);
 * - any non-cancellation failure invalidates the akniga session;
 * - a cold-session getBookDetails completes (lock ordering - the v0.0.1
 *   self-deadlock regression).
 */
class AknigaBookRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: AknigaBookRepository
    private lateinit var cacheDao: FakeSearchCacheDao
    private val requestedPaths = mutableListOf<String>()

    /** Overridable per test: bodies by path prefix. */
    private var updatedPage: String? = null
    private var updatedStatus = 200
    private var searchPageBody: String? = null
    private var bookDataBody: String? = null
    private var tokenBody: String? = null
    private var bookPageBody: String? = null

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
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        val json = Json { ignoreUnknownKeys = true }
        val client = AknigaHttpClient(AknigaCrypto(), json, base, OkHttpClient())
        cacheDao = FakeSearchCacheDao()
        val bookDao = FakeBookDao()
        val chapterDao = FakeChapterDao()
        repository = AknigaBookRepository(
            scraper = AknigaScraper(client, json),
            httpClient = client,
            bookDao = bookDao,
            chapterDao = chapterDao,
            bookCache = FakeBookCache(bookDao, chapterDao),
            searchCacheDao = cacheDao,
            json = json,
        )
        updatedPage = fixture("search_page.html") // /updated/ uses the same card shape
        searchPageBody = fixture("search_page.html")
        tokenBody = """{"token":"dGVzdHRva2Vu","sMsg":"","bStateError":false}"""
        // The recorded book data, with its absolute book URL re-pointed at the
        // MockWebServer (the test NEVER talks to akniga.org). The JSON escapes
        // "/" as "\/"; the server speaks plain HTTP, so the scheme comes from
        // the server URL too.
        val serverBase = server.url("/").toString().trimEnd('/')
        val escapedBase = serverBase.replace("/", "\\/")
        bookDataBody = fixture("bookdata_nohls.json")
            .replace("https:\\/\\/akniga.org\\/", "$escapedBase\\/")
        bookPageBody = fixture("book_page.html")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                val path = request.path.orEmpty()
                if (path.startsWith("/updated/") && updatedStatus != 200) {
                    return MockResponse().setResponseCode(updatedStatus)
                }
                val body: String = when {
                    path.startsWith("/updated/") -> updatedPage.orEmpty()
                    path.startsWith("/search/") -> searchPageBody.orEmpty()
                    path == "/ajax/player/token" -> tokenBody.orEmpty()
                    path.startsWith("/ajax/b/") -> bookDataBody.orEmpty()
                    else -> bookPageBody.orEmpty()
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

    private fun fixture(name: String) = File("src/test/fixtures/akniga/$name").readText()

    // --- F5.0: the SourcePage contract ---

    @Test
    fun searchReturnsFreshPageWithFullPageAndCursor() {
        val page = runBlocking {
            repository.search(SearchQuery(query = "Ежик", source = BookSource.AKNINGA))
        }
        // The fixture's raw page holds 12 cards (one of them subscription-
        // excluded): fullPage judges the RAW page, not the 11 survivors.
        assertTrue(page.fullPage)
        assertEquals("1", page.nextCursor)
        assertFalse(page.partial)
        assertFalse(page.fromCache)
        assertEquals(11, page.books.size)
    }

    @Test
    fun cacheHitServesFromCacheWithoutRequests() {
        runBlocking { repository.search(SearchQuery(query = "cached", source = BookSource.AKNINGA)) }
        val afterFirst = requestedPaths.size
        val second = runBlocking {
            repository.search(SearchQuery(query = "cached", source = BookSource.AKNINGA))
        }
        assertTrue(second.fromCache)
        // F5 review fix 3: the cache hit carries the STORED continuation
        // flags (fullPage + cursor), so load-more keeps working offline.
        assertTrue(second.fullPage)
        assertEquals("1", second.nextCursor)
        assertEquals(afterFirst, requestedPaths.size)
    }

    @Test
    fun aCancellationNeverWipesTheAknigaSession() {
        // Review round 2, item 13: the federation's outer timeout lands in the
        // repository as a TimeoutCancellationException (captured by catching)
        // - wiping the session on it would reset key and token for every 8s
        // timeout. The session must survive: the next details flow reuses the
        // cached key and token (no key-page fetch, no token post).
        runBlocking { repository.getBookDetails("123", BookSource.AKNINGA) }
        val keyAndTokenRequestsAfterFirst = requestedPaths.count {
            it == "/" || it.startsWith("/book/") || it == "/ajax/player/token"
        }
        assertTrue("the session was established", keyAndTokenRequestsAfterFirst > 0)
        val afterEstablished = requestedPaths.size
        // A search whose budget dies mid-flight (the 2s throttle gap alone
        // outlasts this timeout) - the caller's cancellation, not a failure.
        val outcome = org.readaloud.app.util.catching {
            runBlocking {
                kotlinx.coroutines.withTimeout(200) {
                    repository.search(SearchQuery(query = "timeout", source = BookSource.AKNINGA))
                }
            }
        }
        assertTrue("the timeout cancelled the search", outcome.isFailure)
        runBlocking { repository.getBookDetails("123", BookSource.AKNINGA) }
        // The second details flow re-fetched ONLY the book data: key page,
        // token post and book page fetch counts did not grow.
        val keyAndTokenAfterThird = requestedPaths.count {
            it == "/" || it.startsWith("/book/") || it == "/ajax/player/token"
        }
        assertEquals(
            "no key/token re-fetch after the cancellation",
            keyAndTokenRequestsAfterFirst,
            keyAndTokenAfterThird,
        )
        assertTrue(requestedPaths.size > afterEstablished)
    }

    @Test
    fun failedSearchThrowsAndCachesNothing() {
        // F5.0: a failed fetch throws (F5.3: and resets the session) - the
        // old `getOrDefault(emptyList())` turned outages into empty pages.
        searchPageBody = "Hacking attemp!"
        val outcome = catching {
            runBlocking { repository.search(SearchQuery(query = "x", source = BookSource.AKNINGA)) }
        }
        assertTrue(outcome.isFailure)
        assertTrue(cacheDao.cache.isEmpty())
    }

    @Test
    fun failedUpdatedThrowsInsteadOfAnEmptyFeed() {
        // F5.6/F8.2 support: the /updated/ page no longer swallows failures
        // into an empty feed.
        updatedStatus = 500
        val outcome = catching {
            runBlocking { repository.getNewReleases(BookSource.AKNINGA, 0) }
        }
        assertTrue(outcome.isFailure)
        assertTrue(cacheDao.cache.isEmpty())
    }

    // --- M11: first-open metadata ---

    @Test
    fun firstOpenFetchesMetadataFromBookDataUrl() {
        // M11: no cached row exists, yet bookData carries the page URL - the
        // JSON-LD metadata must be fetched on the FIRST open (the old code
        // only used cachedBook.sourceUrl and skipped metadata until the
        // second open).
        val details = runBlocking {
            kotlinx.coroutines.withTimeout(60_000) {
                repository.getBookDetails("103663", BookSource.AKNINGA)
            }
        }
        assertTrue(
            "the book page was fetched for metadata",
            requestedPaths.any { it.contains("vecherov-sergey-ezhik-pushok") },
        )
        assertEquals("Ежик Пушок", details.book.title)
        assertEquals("Вечеров Сергей", details.book.author)
        assertTrue(details.book.url!!.contains("vecherov-sergey-ezhik-pushok"))
        assertTrue(details.chapters.isNotEmpty())
    }

    @Test
    fun detailOverlaysNativeRatingAfterCacheReadBack() {
        val details = runBlocking {
            kotlinx.coroutines.withTimeout(60_000) {
                repository.getBookDetails("103663", BookSource.AKNINGA)
            }
        }

        assertEquals(5.0, details.book.rating!!, 1e-9)
        assertEquals(2, details.book.ratingCount)
    }

    @Test
    fun zeroDetailRatingAndVoteCountAreNotPublished() {
        bookPageBody = fixture("book_page.html").replace("\"ratingValue\":5", "\"ratingValue\":0")

        val details = runBlocking {
            kotlinx.coroutines.withTimeout(60_000) {
                repository.getBookDetails("103663", BookSource.AKNINGA)
            }
        }

        assertNull(details.book.rating)
        assertNull(details.book.ratingCount)
    }

    // --- Failure honesty ---

    @Test
    fun nullAudioUrlRaisesUnavailable() {
        // The res blob is gone: no audio URL can be decrypted - the browser
        // fallback, not a book with silent chapters.
        bookDataBody = """{"title":"t","titleonly":"Ежик Пушок","author":"a","items":[]}"""
        val outcome = catching {
            runBlocking { repository.getBookDetails("103663", BookSource.AKNINGA) }
        }
        assertTrue(outcome.isFailure)
        assertTrue(
            outcome.exceptionOrNull() is AknigaBookRepository.AknigaUnavailableException,
        )
    }

    @Test
    fun tokenFailureInvalidatesTheSessionForTheNextCall() {
        // F5.3: ANY non-cancellation failure resets the session. The first
        // call fails (blocked token endpoint); the SECOND call starts from a
        // fresh security key page - the observable effect of the reset.
        var blockToken = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                val path = request.path.orEmpty()
                return when {
                    path == "/ajax/player/token" && blockToken ->
                        MockResponse().setResponseCode(403)
                    path == "/ajax/player/token" ->
                        MockResponse().setBody(tokenBody.orEmpty())
                    path.startsWith("/ajax/b/") -> MockResponse().setBody(bookDataBody.orEmpty())
                    else -> MockResponse().setBody(bookPageBody.orEmpty())
                }
            }
        }
        val first = catching {
            runBlocking { repository.getBookDetails("103663", BookSource.AKNINGA) }
        }
        assertTrue(first.isFailure)
        val pathsBeforeSecond = requestedPaths.size
        blockToken = false
        val second = catching {
            runBlocking {
                kotlinx.coroutines.withTimeout(60_000) {
                    repository.getBookDetails("103663", BookSource.AKNINGA)
                }
            }
        }
        assertTrue("the recovered session completes the flow", second.isSuccess)
        val secondCallPaths = requestedPaths.drop(pathsBeforeSecond)
        assertEquals(
            "the fresh call re-fetches the security key first (session was reset)",
            "/",
            secondCallPaths.firstOrNull(),
        )
    }

    @Test
    fun coldSessionGetBookDetailsCompletes() {
        // Lock ordering: a cold session (no key, no token) walks key page ->
        // token -> book data -> metadata without the v0.0.1 mutex self-deadlock;
        // the timeout turns a hang into a failure.
        val details = runBlocking {
            kotlinx.coroutines.withTimeout(60_000) {
                repository.getBookDetails("103663", BookSource.AKNINGA)
            }
        }
        assertNotNull(details.book.title)
        val paths = requestedPaths
        assertEquals("/", paths[0]) // security key page
        assertEquals("/ajax/player/token", paths[1])
        assertTrue(paths[2].startsWith("/ajax/b/"))
    }

    @Test
    fun subscriptionCardsNeverEnterSearchResults() {
        // F5.3: the "Подписка" card (bid 4203) is excluded from search pages,
        // matching the paid-book rule.
        val page = runBlocking {
            repository.search(SearchQuery(query = "Ежик", source = BookSource.AKNINGA))
        }
        assertNull(page.books.firstOrNull { it.id == "4203" })
    }

    @Test
    fun loadMoreRequestsPagePlusOne() {
        // Review remediation M10: every akniga listing path paginates
        // /page{page+1}/ (page index 1 -> /page2/), as /updated/ does.
        requestedPaths.clear()
        runBlocking {
            repository.search(SearchQuery(query = "Ежик", source = BookSource.AKNINGA, page = 1))
        }
        assertTrue(
            "expected /search/books/page2/, got $requestedPaths",
            requestedPaths.any { it.startsWith("/search/books/page2/") },
        )
    }
}
