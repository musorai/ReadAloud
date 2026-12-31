// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.remote.akniga.AknigaCrypto
import org.readaloud.app.data.remote.akniga.AknigaHttpClient
import org.readaloud.app.data.remote.akniga.AknigaScraper
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import org.readaloud.app.data.remote.librofm.LibroFmApi
import org.readaloud.app.data.remote.librofm.LibroFmAuthManager
import org.readaloud.app.data.remote.librofm.LibroFmHttpClient
import org.readaloud.app.data.remote.librofm.LibroFmSessionBootstrap
import org.readaloud.app.data.remote.litres.LitresApi
import org.readaloud.app.data.remote.litres.LitresAuthManager
import org.readaloud.app.data.remote.litres.LitresCookieStore
import org.readaloud.app.data.remote.litres.LitresHttpClient
import org.readaloud.app.data.remote.litres.LitresSessionBootstrap
import org.readaloud.app.data.remote.yandex.YandexAuthManager
import org.readaloud.app.data.remote.yandex.YandexGraphQlClient
import org.readaloud.app.data.remote.yandex.YandexHttpClient
import org.readaloud.app.data.repository.AknigaBookRepository
import org.readaloud.app.data.repository.KnigavuheBookRepository
import org.readaloud.app.data.repository.KnigavuheSearchPageMemo
import org.readaloud.app.data.repository.LibriVoxBookRepository
import org.readaloud.app.data.repository.LibroFmBookRepository
import org.readaloud.app.data.repository.LitresBookRepository
import org.readaloud.app.data.repository.YandexBookRepository
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.OfflineException
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.testing.FakeBookCache
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.TestSettingsRepository
import retrofit2.Retrofit

class CachedPageDecodeContractTest {
    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var server: MockWebServer
    private lateinit var cache: MemorySearchCacheDao
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private var online = true

    @Before
    fun setUp() {
        cache = MemorySearchCacheDao()
        requests.clear()
        online = true
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requests += path
                val body = when {
                    request.method == "POST" -> fixture("yandex/search_response.json")
                    path.startsWith("/api/v10/") -> fixture("librofm/search_dune_p1.json")
                    path.startsWith("/foundation/api/") -> fixture("litres/search_offset0.json")
                    path.startsWith("/search/books/") || path.startsWith("/updated/") ->
                        fixture("akniga/search_page.html")
                    path.startsWith("/search/") -> fixture("knigavuhe/search_gospodin_zima.html")
                    path.startsWith("/rss/") -> fixture("knigavuhe/rss.xml")
                        .replace("https://knigavuhe.org", server.url("/").toString().trimEnd('/'))
                    path.startsWith("/audiobooks/") -> """
                        {"books":[{"id":"fresh-1","title":"Fresh","author":"Author",
                        "language":"English","coverart_jpg":"https://covers.test/1.jpg"}]}
                    """.trimIndent()
                    else -> fixture("knigavuhe/book_most_trolley.html")
                }
                return MockResponse().setBody(body)
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun unknownFieldsAndCoercibleEnumsRemainReadable() {
        val envelope = CachedPageEnvelope.decode(
            Json,
            """
                {
                  "books": [{
                    "id": "book-1",
                    "source": "LIBRIVOX",
                    "title": "Cached title",
                    "author": "Cached author",
                    "narrationType": "FUTURE_NARRATION",
                    "futureBookField": true
                  }],
                  "fullPage": true,
                  "nextCursor": "7",
                  "futureEnvelopeField": { "anything": "goes" }
                }
            """.trimIndent(),
        )

        assertTrue(envelope.fullPage)
        assertEquals("7", envelope.nextCursor)
        assertEquals("book-1", envelope.books.single().id)
        assertEquals(NarrationType.UNKNOWN, envelope.books.single().narrationType)
    }

    @Test
    fun malformedEnvelopeBecomesCacheMissAtAllNamedSites() = runBlocking {
        val bookDao = FakeBookDao()
        val chapterDao = FakeChapterDao()
        val bookCache = FakeBookCache(bookDao, chapterDao)
        val base = server.url("/").toString().trimEnd('/')

        val libriVoxApi = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build().create(LibriVoxApi::class.java)
        val monitor = object : NetworkMonitor {
            override val isOnline = flowOf(true)
            override val isOnWifiFlow = flowOf(true)
            override fun isCurrentlyOnline() = online
            override fun isOnWifi() = true
        }
        val libriVox = LibriVoxBookRepository(
            libriVoxApi, bookDao, chapterDao, bookCache, cache, monitor, json,
            TestSettingsRepository(), 12_000L,
        )
        val libriVoxQuery = SearchQuery("tolstoy", BookSource.LIBRIVOX, pageSize = 1)
        val libriVoxSearchKey = "LIBRIVOX:tolstoy:-:0"
        seed(libriVoxSearchKey)
        assertCacheMiss(libriVoxSearchKey) { libriVox.search(libriVoxQuery) }
        seed(libriVoxSearchKey, stale = true)
        online = false
        val searchRequests = requests.size
        assertTrue(runCatching { libriVox.search(libriVoxQuery) }.exceptionOrNull() is OfflineException)
        assertEquals(searchRequests, requests.size)
        online = true

        val libriVoxReleasesKey = "LIBRIVOX:newest-curated:0"
        seed(libriVoxReleasesKey)
        assertCacheMiss(libriVoxReleasesKey) { libriVox.getNewReleases(BookSource.LIBRIVOX, 0) }
        seed(libriVoxReleasesKey, stale = true)
        online = false
        val releaseRequests = requests.size
        assertTrue(
            runCatching { libriVox.getNewReleases(BookSource.LIBRIVOX, 0) }
                .exceptionOrNull() is OfflineException,
        )
        assertEquals(releaseRequests, requests.size)
        online = true

        val aknigaClient = AknigaHttpClient(AknigaCrypto(), json, base, OkHttpClient())
        val akniga = AknigaBookRepository(
            AknigaScraper(aknigaClient, json), aknigaClient, bookDao, chapterDao,
            bookCache, cache, json,
        )
        seed("AKNINGA:dostoevsky:-:0")
        assertCacheMiss("AKNINGA:dostoevsky:-:0") {
            akniga.search(SearchQuery("dostoevsky", BookSource.AKNINGA))
        }
        seed("AKNINGA:updated:0")
        assertCacheMiss("AKNINGA:updated:0") { akniga.getNewReleases(BookSource.AKNINGA, 0) }

        val knigavuheClient = KnigavuheHttpClient(base, OkHttpClient())
        val knigavuhe = KnigavuheBookRepository(
            KnigavuheScraper(knigavuheClient, json, base), knigavuheClient, bookDao,
            chapterDao, bookCache, cache, json, KnigavuheSearchPageMemo(),
        )
        seed("KNIGAVUHE:most:-:0")
        assertCacheMiss("KNIGAVUHE:most:-:0") {
            knigavuhe.search(SearchQuery("most", BookSource.KNIGAVUHE, pageSize = 1))
        }
        seed("KNIGAVUHE:rss:0")
        assertCacheMiss("KNIGAVUHE:rss:0") { knigavuhe.getNewReleases(BookSource.KNIGAVUHE, 0) }

        val yandexHttp = YandexHttpClient()
        val yandexAuth = YandexAuthManager(secretStore())
        val yandex = YandexBookRepository(
            base, yandexHttp, YandexGraphQlClient(base, yandexHttp, json), yandexAuth,
            bookDao, chapterDao, cache, bookCache, json,
        )
        seed("YANDEX_BOOKS:dune:-:0")
        assertCacheMiss("YANDEX_BOOKS:dune:-:0") {
            yandex.search(SearchQuery("dune", BookSource.YANDEX_BOOKS))
        }

        val libroHttp = LibroFmHttpClient(OkHttpClient(), setOf("${server.hostName}:${server.port}"))
        val libroAuth = LibroFmAuthManager(base, secretStore(), libroHttp, json)
        val libro = LibroFmBookRepository(
            LibroFmApi(base, libroHttp, json), json, bookDao, chapterDao, cache, bookCache,
            libroAuth, LibroFmSessionBootstrap(libroAuth),
        )
        seed("LIBRO_FM:dune:-:0")
        assertCacheMiss("LIBRO_FM:dune:-:0") {
            libro.search(SearchQuery("dune", BookSource.LIBRO_FM))
        }

        val cookieStore = LitresCookieStore(secretStore())
        val litresApi = LitresApi(LitresHttpClient(cookieStore), json).also { it.useTestBaseUrl(base) }
        val litresAuth = LitresAuthManager(
            cookieStore, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
        val litres = LitresBookRepository(
            litresApi, json, bookDao, chapterDao, cache, bookCache, cookieStore,
            litresAuth, LitresSessionBootstrap(litresAuth),
        )
        val litresQuery = SearchQuery("dune", BookSource.LITRES, pageSize = 1)
        val litresKey = LitresBookRepository.cacheKey(litresQuery)
        seed(litresKey)
        assertCacheMiss(litresKey) { litres.search(litresQuery) }
    }

    private suspend fun assertCacheMiss(key: String, call: suspend () -> SourcePage) {
        val before = requests.size
        val page = call()
        assertFalse("$key served a malformed envelope", page.fromCache)
        assertTrue("$key did not refetch", requests.size > before)
        CachedPageEnvelope.decode(json, cache.getAny(key)!!.resultsJson)
    }

    private fun seed(key: String, stale: Boolean = false) {
        cache.entries[key] = SearchCacheEntity(
            key = key,
            source = key.substringBefore(':'),
            query = "",
            resultsJson = """{"books":[""",
            cachedAt = System.currentTimeMillis() - if (stale) 2 * 60 * 60 * 1000 else 0,
        )
    }

    private fun secretStore() = SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher())

    private fun fixture(path: String) = File("src/test/fixtures/$path").readText()

    private class MemorySearchCacheDao : SearchCacheDao {
        val entries = mutableMapOf<String, SearchCacheEntity>()
        override suspend fun getFresh(key: String, minCachedAt: Long) =
            entries[key]?.takeIf { it.cachedAt >= minCachedAt }
        override suspend fun getAny(key: String) = entries[key]
        override suspend fun upsert(entry: SearchCacheEntity) {
            entries[entry.key] = entry
        }
        override suspend fun deleteExpired(maxAge: Long) = Unit
        override suspend fun clear() = Unit
    }
}
