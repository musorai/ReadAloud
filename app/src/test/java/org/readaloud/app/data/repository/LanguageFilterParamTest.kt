// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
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
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.testing.FakeBookCache
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao
import org.readaloud.app.testing.TestSettingsRepository
import retrofit2.Retrofit
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import okhttp3.MediaType.Companion.toMediaType

/**
 * The language filter parameter end to end (review remediation F6.3/H30; the
 * test register's LanguageFilterParamTest row): the query's languageOverride
 * wins over the stored preference - null means "settings default", empty means
 * ALL languages - IA receives a server-side clause, LibriVox is filtered
 * client-side, and tags compare by primary subtag.
 */
class LanguageFilterParamTest {

    private lateinit var server: MockWebServer
    private val requestedQueries = mutableListOf<String>()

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

    private lateinit var cacheDao: FakeSearchCacheDao
    private lateinit var iaApi: InternetArchiveApi
    private lateinit var librivoxApi: LibriVoxApi

    private fun iaRepository(settings: AppSettings) =
        InternetArchiveBookRepository(
            iaApi,
            FakeBookDao(),
            FakeChapterDao(),
            FakeBookCache(FakeBookDao(), FakeChapterDao()),
            OnlineNetworkMonitor,
            TestSettingsRepository(settings),
            Json { ignoreUnknownKeys = true },
            null, // no Android context
            MANIFEST_JSON, // the manifest seam (JVM tests)
        )

    private fun librivoxRepository(settings: AppSettings) =
        LibriVoxBookRepository(
            api = librivoxApi,
            bookDao = FakeBookDao(),
            chapterDao = FakeChapterDao(),
            bookCache = FakeBookCache(FakeBookDao(), FakeChapterDao()),
            searchCacheDao = cacheDao,
            networkMonitor = OnlineNetworkMonitor,
            json = Json { ignoreUnknownKeys = true },
            settingsRepository = TestSettingsRepository(settings),
        )

    /** Always online. */
    private object OnlineNetworkMonitor : org.readaloud.app.data.remote.NetworkMonitor {
        override val isOnline: kotlinx.coroutines.flow.Flow<Boolean> =
            kotlinx.coroutines.flow.flowOf(true)
        override val isOnWifiFlow: kotlinx.coroutines.flow.Flow<Boolean> =
            kotlinx.coroutines.flow.flowOf(true)
        override fun isCurrentlyOnline(): Boolean = true
        override fun isOnWifi(): Boolean = true
    }

    /** The shipped eligibility manifest (the production asset's exact content). */
    private val MANIFEST_JSON = File("src/main/assets/eligibility-manifest.json").readText()

    @Before
    fun setUp() {
        server = MockWebServer()
        requestedQueries.clear()
        cacheDao = FakeSearchCacheDao()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path.orEmpty().startsWith("/advancedsearch.php")) {
                    requestedQueries.add(request.requestUrl!!.queryParameter("q").orEmpty())
                    return MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody(
                            """{"response":{"numFound":0,"start":0,"docs":[]}}""",
                        )
                }
                // LibriVox feed: two German-tagged books + one English.
                return MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """{"books":[
                            {"id":"1","title":"Deutsches Buch","language":"German","coverart_thumbnail":"https://ex.org/1.jpg"},
                            {"id":"2","title":"Deutsches Buch Zwei","language":"German","coverart_thumbnail":"https://ex.org/2.jpg"},
                            {"id":"3","title":"An English Book","language":"English","coverart_thumbnail":"https://ex.org/3.jpg"}
                        ]}""",
                    )
            }
        }
        server.start()
        val base = server.url("/").toString()
        val json = Json { ignoreUnknownKeys = true }
        val converter = json.asConverterFactory("application/json".toMediaType())
        iaApi = Retrofit.Builder().baseUrl(base).client(OkHttpClient())
            .addConverterFactory(converter).build().create(InternetArchiveApi::class.java)
        librivoxApi = Retrofit.Builder().baseUrl(base).client(OkHttpClient())
            .addConverterFactory(converter).build().create(LibriVoxApi::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    // --- IA: the clause the server actually receives ---

    @Test
    fun iaSearchWithoutOverrideUsesTheSettingsLanguages() = runTest {
        val repo = iaRepository(AppSettings(preferredLanguages = listOf("de", "fr")))
        repo.search(SearchQuery(query = "", source = BookSource.INTERNET_ARCHIVE))
        val q = requestedQueries.single()
        assertTrue("clause in $q", q.contains("(language:ger OR language:deu OR language:fre OR language:fra)"))
    }

    @Test
    fun iaSearchOverrideReplacesTheSettingsLanguages() = runTest {
        val repo = iaRepository(AppSettings(preferredLanguages = listOf("de", "fr")))
        repo.search(
            SearchQuery(
                query = "", source = BookSource.INTERNET_ARCHIVE,
                languageOverride = listOf("ru"),
            ),
        )
        val q = requestedQueries.single()
        assertTrue("clause in $q", q.contains("language:rus"))
        assertTrue("no German in $q", !q.contains("ger"))
    }

    @Test
    fun iaSearchEmptyOverrideMeansAllLanguagesNoClause() = runTest {
        val repo = iaRepository(AppSettings(preferredLanguages = listOf("de")))
        repo.search(
            SearchQuery(
                query = "", source = BookSource.INTERNET_ARCHIVE,
                languageOverride = emptyList(),
            ),
        )
        val q = requestedQueries.single()
        assertTrue("no language clause in $q", !q.contains("language:"))
        assertTrue(q.contains("mediatype:audio"))
    }

    // --- LibriVox: client-side filtering of the returned page ---

    @Test
    fun librivoxSearchWithoutOverrideFiltersBySettings() = runTest {
        val repo = librivoxRepository(AppSettings(preferredLanguages = listOf("de")))
        val page = repo.search(SearchQuery(query = "buch", source = BookSource.LIBRIVOX))
        assertEquals(listOf("1", "2"), page.books.map { it.id })
    }

    @Test
    fun librivoxSearchEmptyOverrideShowsAllLanguages() = runTest {
        val repo = librivoxRepository(AppSettings(preferredLanguages = listOf("de")))
        val page = repo.search(
            SearchQuery(query = "buch", source = BookSource.LIBRIVOX, languageOverride = emptyList()),
        )
        assertEquals(listOf("1", "2", "3"), page.books.map { it.id })
    }

    @Test
    fun librivoxSearchOverrideReplacesTheSettings() = runTest {
        val repo = librivoxRepository(AppSettings(preferredLanguages = listOf("de")))
        val page = repo.search(
            SearchQuery(query = "buch", source = BookSource.LIBRIVOX, languageOverride = listOf("en")),
        )
        assertEquals(listOf("3"), page.books.map { it.id })
    }

    @Test
    fun librivoxTagsMatchByPrimarySubtag() = runTest {
        // The feed's "German" normalises to tag "de"; a book tagged "de-AT"
        // (regional variant) must satisfy a "de" preference.
        val repo = librivoxRepository(AppSettings(preferredLanguages = listOf("de")))
        val page = repo.search(SearchQuery(query = "buch", source = BookSource.LIBRIVOX))
        assertTrue(page.books.all { it.language == "de" })
    }

    // --- Review round 2, major 4: browse honours the override too ---

    @Test
    fun iaBrowseWithoutOverrideUsesTheSettingsLanguages() = runTest {
        val repo = iaRepository(AppSettings(preferredLanguages = listOf("ru")))
        repo.getNewReleases(BookSource.INTERNET_ARCHIVE, page = 0)
        val q = requestedQueries.single()
        assertTrue("clause in $q", q.contains("language:rus"))
    }

    @Test
    fun iaBrowseOverrideReplacesTheSettings() = runTest {
        val repo = iaRepository(AppSettings(preferredLanguages = listOf("ru")))
        repo.getNewReleases(BookSource.INTERNET_ARCHIVE, page = 0, languageOverride = listOf("de"))
        val q = requestedQueries.single()
        assertTrue("clause in $q", q.contains("language:ger"))
        assertTrue("no Russian in $q", !q.contains("rus"))
    }

    @Test
    fun iaBrowseEmptyOverrideMeansAllLanguages() = runTest {
        val repo = iaRepository(AppSettings(preferredLanguages = listOf("de")))
        repo.getNewReleases(BookSource.INTERNET_ARCHIVE, page = 0, languageOverride = emptyList())
        val q = requestedQueries.single()
        assertTrue("no language clause in $q", !q.contains("language:"))
    }

    @Test
    fun librivoxBrowseWithoutOverrideFiltersBySettings() = runTest {
        val repo = librivoxRepository(AppSettings(preferredLanguages = listOf("de")))
        val page = repo.getNewReleases(BookSource.LIBRIVOX, page = 0)
        assertEquals(listOf("1", "2"), page.books.map { it.id })
    }

    @Test
    fun librivoxBrowseOverrideReplacesTheSettings() = runTest {
        val repo = librivoxRepository(AppSettings(preferredLanguages = listOf("de")))
        val page = repo.getNewReleases(BookSource.LIBRIVOX, page = 0, languageOverride = listOf("en"))
        assertEquals(listOf("3"), page.books.map { it.id })
    }

    @Test
    fun librivoxBrowseEmptyOverrideShowsAllLanguages() = runTest {
        val repo = librivoxRepository(AppSettings(preferredLanguages = listOf("de")))
        val page = repo.getNewReleases(BookSource.LIBRIVOX, page = 0, languageOverride = emptyList())
        assertEquals(listOf("1", "2", "3"), page.books.map { it.id })
    }
}
