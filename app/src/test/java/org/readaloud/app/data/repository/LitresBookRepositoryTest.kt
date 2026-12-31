// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.remote.litres.LitresApi
import org.readaloud.app.data.remote.litres.LitresAuthManager
import org.readaloud.app.data.remote.litres.LitresCookieStore
import org.readaloud.app.data.remote.litres.LitresHttpClient
import org.readaloud.app.data.remote.litres.LitresSessionBootstrap
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.testing.FakeBookCache
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * Litres feed honesty: `getNewReleases` never fetches the popularity-sorted
 * free collection (no anonymous chronological new-releases endpoint is
 * verified), and the explicit `getPopularFreeFeed` lane owns that collection
 * with 0-based page-index continuation tokens.
 */
class LitresBookRepositoryTest {

    private class NoOpSearchCacheDao : SearchCacheDao {
        override suspend fun getFresh(key: String, minCachedAt: Long): SearchCacheEntity? = null
        override suspend fun getAny(key: String): SearchCacheEntity? = null
        override suspend fun upsert(entry: SearchCacheEntity) = Unit
        override suspend fun deleteExpired(maxAge: Long) = Unit
        override suspend fun clear() = Unit
    }

    private class UnusedBookRepository : BookRepository {
        override suspend fun search(query: SearchQuery): SourcePage = error("unused")
        override suspend fun getNewReleases(
            source: BookSource,
            page: Int,
            languageOverride: List<String>?,
        ): SourcePage = error("unused")
        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails = error("unused")
        override fun getBookmarks(): Flow<List<Book>> = flowOf(emptyList())
        override suspend fun setBookmarked(book: Book, bookmarked: Boolean) = Unit
        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? = null
        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? = null
    }

    private lateinit var server: MockWebServer
    private lateinit var api: LitresApi
    private lateinit var repository: LitresBookRepository
    private lateinit var cookieStore: LitresCookieStore
    private val json = Json { ignoreUnknownKeys = true }

    private fun fixture(name: String) = File("src/test/fixtures/litres/$name").readText()

    /** Rebuilds the LI0 free-collection envelope with [count] cards and [nextPage]. */
    private fun collectionBody(count: Int, nextPage: String?): String {
        val root = json.parseToJsonElement(fixture("collection_free_audiobooks_offset0.json")).jsonObject
        val payload = root.getValue("payload").jsonObject
        val data = payload.getValue("data").jsonArray.take(count)
        val nextElement = if (nextPage == null) kotlinx.serialization.json.JsonNull else kotlinx.serialization.json.JsonPrimitive(nextPage)
        val pagination = buildJsonObject { put("next_page", nextElement) }
        val modified = JsonObject(
            root + ("payload" to JsonObject(payload + ("data" to JsonArray(data)) + ("pagination" to pagination))),
        )
        return json.encodeToString(JsonObject.serializer(), modified)
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cookieStore = LitresCookieStore(
            SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher()),
        )
        api = LitresApi(httpClient = LitresHttpClient(cookieStore), json = json)
            .also { it.useTestBaseUrl(server.url("/").toString().removeSuffix("/")) }
        val bookDao = FakeBookDao()
        val chapterDao = FakeChapterDao()
        val authManager = LitresAuthManager(
            cookieStore,
            CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined),
        )
        repository = LitresBookRepository(
            api = api,
            json = json,
            bookDao = bookDao,
            chapterDao = chapterDao,
            searchCacheDao = NoOpSearchCacheDao(),
            bookCache = FakeBookCache(bookDao, chapterDao),
            cookieStore = cookieStore,
            authManager = authManager,
            bootstrap = LitresSessionBootstrap(authManager),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun getNewReleasesPerformsZeroHttpRequestsAndReturnsHonestEmpty() = runTest {
        // Even with a collection page enqueued, New releases never touches it.
        server.enqueue(MockResponse().setBody(fixture("collection_free_audiobooks_offset0.json")))

        val page = repository.getNewReleases(BookSource.LITRES, page = 0)

        assertTrue(page.books.isEmpty())
        assertFalse(page.fullPage)
        assertNull(page.nextCursor)
        assertEquals("no chronological Litres feed may fetch the popular collection", 0, server.requestCount)
    }

    @Test
    fun getPopularFreeFeedMapsCardsAndRatingsAndUsesPageIndexTokens() = runTest {
        server.enqueue(MockResponse().setBody(collectionBody(24, "/api/collections/collections/besplatnie-knigi/arts/facets?limit=24&offset=24")))
        server.enqueue(MockResponse().setBody(collectionBody(24, "/api/collections/collections/besplatnie-knigi/arts/facets?limit=24&offset=48")))
        server.enqueue(MockResponse().setBody(collectionBody(5, null)))

        val page0 = repository.getPopularFreeFeed(BookSource.LITRES, page = 0)
        val page1 = repository.getPopularFreeFeed(BookSource.LITRES, page = 1)
        val shortPage = repository.getPopularFreeFeed(BookSource.LITRES, page = 2)

        assertEquals(24, page0.books.size)
        assertEquals("73447793", page0.books.first().id)
        assertEquals(BookSource.LITRES, page0.books.first().source)
        assertEquals("Друид. Том 1. Жизнь взаймы", page0.books.first().title)
        assertEquals(4.72, page0.books.first().rating!!, 1e-9)
        assertEquals(754, page0.books.first().ratingCount)
        assertTrue(page0.books.all { it.source == BookSource.LITRES })
        assertTrue(page0.fullPage)
        assertEquals("nextCursor is the next 0-based PAGE INDEX, not raw offset 24", "1", page0.nextCursor)

        assertEquals(24, page1.books.size)
        assertTrue(page1.fullPage)
        assertEquals("2", page1.nextCursor)

        assertEquals(5, shortPage.books.size)
        assertFalse("a short raw page ends the lane honestly", shortPage.fullPage)
        assertNull(shortPage.nextCursor)

        val req0 = server.takeRequest()
        val req1 = server.takeRequest()
        val req2 = server.takeRequest()
        assertTrue(req0.path!!.contains("/foundation/api/collections/collections/besplatnie-knigi/arts/facets"))
        assertTrue(req0.path!!.contains("o=popular"))
        assertTrue(req0.path!!.contains("limit=24"))
        assertTrue(req0.path!!.contains("offset=0"))
        assertTrue(req1.path!!.contains("o=popular"))
        assertTrue("page index 1 maps to raw offset 24", req1.path!!.contains("offset=24"))
        assertTrue("page index 2 maps to raw offset 48", req2.path!!.contains("offset=48"))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun getPopularFreeFeedSuppressesZeroRatingAndItsVoteCount() = runTest {
        val body = collectionBody(1, null)
        val zeroRatedBody = body.replace(
            Regex("\"rated_avg\"\\s*:\\s*4\\.72"),
            "\"rated_avg\":0.0",
        )
        assertTrue("the fixture rating was replaced", zeroRatedBody != body)
        server.enqueue(MockResponse().setBody(zeroRatedBody))

        val book = repository.getPopularFreeFeed(BookSource.LITRES, page = 0).books.first()

        assertNull(book.rating)
        assertNull(book.ratingCount)
    }

    @Test
    fun getPopularFreeFeedReturnsNullCursorWhenFullPageHasNoNextOffset() = runTest {
        // 24 items (fullPage from raw page size) but pagination.next_page null.
        server.enqueue(MockResponse().setBody(collectionBody(24, null)))
        val page = repository.getPopularFreeFeed(BookSource.LITRES, page = 0)
        assertTrue(page.fullPage)
        assertNull(page.nextCursor)
    }

    @Test
    fun routerForwardsGetPopularFreeFeedToLitresAndOtherSourcesDefaultEmpty() = runTest {
        server.enqueue(MockResponse().setBody(collectionBody(24, "/api/collections/collections/besplatnie-knigi/arts/facets?limit=24&offset=24")))
        val router = BookRepositoryRouter(
            UnusedBookRepository(), // librivox
            UnusedBookRepository(), // akniga
            UnusedBookRepository(), // audiobookshelf
            UnusedBookRepository(), // internetArchive
            UnusedBookRepository(), // knigavuhe
            UnusedBookRepository(), // yandexBooks
            UnusedBookRepository(), // libroFm
            repository, // litres
            object : NetworkMonitor {
                override val isOnline: Flow<Boolean> = flowOf(true)
                override val isOnWifiFlow: Flow<Boolean> = flowOf(true)
                override fun isCurrentlyOnline(): Boolean = true
                override fun isOnWifi(): Boolean = true
            },
            UnusedBookRepository(), // youtube
        )

        val litresPage = router.getPopularFreeFeed(BookSource.LITRES, page = 1)
        assertEquals(24, litresPage.books.size)
        assertEquals("2", litresPage.nextCursor)
        assertTrue(server.takeRequest().path!!.contains("offset=24"))

        // Unsupported sources get the interface's honest default empty, with no Litres HTTP call.
        val unsupported = router.getPopularFreeFeed(BookSource.LIBRIVOX, page = 0)
        assertTrue(unsupported.books.isEmpty())
        assertEquals(1, server.requestCount)
    }
}
