// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.BookCache
import org.readaloud.app.data.local.RoomBookCache
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.data.local.prefs.AndroidSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.remote.abs.AbsApi
import org.readaloud.app.data.remote.abs.AbsBookRepository
import org.readaloud.app.data.remote.abs.AbsClient
import org.readaloud.app.data.remote.abs.AbsConnectionManager
import org.readaloud.app.data.remote.abs.AbsHostHolder
import org.readaloud.app.data.remote.abs.AbsSessionBootstrap
import org.readaloud.app.data.remote.abs.AbsTokenHolder
import org.readaloud.app.data.remote.akniga.AknigaCrypto
import org.readaloud.app.data.remote.akniga.AknigaHttpClient
import org.readaloud.app.data.remote.akniga.AknigaScraper
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.Retrofit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File

/**
 * The F1.7 persistence contract test (review remediation plan T3): EVERY
 * source's getBookDetails runs against MockWebServer + the real in-memory Room
 * (through [RoomBookCache]) over a book the user owns - bookmarked, pinned,
 * played, enriched with a work key, one chapter downloaded and one stale
 * downloaded chapter that left the source's listing. Nothing user-owned may
 * change (the C1 regression destroyed exactly this data), and the metadata
 * still refreshes.
 */
@RunWith(AndroidJUnit4::class)
@MediumTest
class BookCacheContractTest {

    private lateinit var server: MockWebServer
    private lateinit var database: ReadAloudDatabase
    private lateinit var bookCache: BookCache
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val testContext get() = InstrumentationRegistry.getInstrumentation().context

    @Before
    fun setup() {
        server = MockWebServer()
        server.dispatcher = pathDispatcher()
        server.start()
        database = Room.inMemoryDatabaseBuilder(targetContext, ReadAloudDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bookCache = RoomBookCache(database, database.bookDao(), database.chapterDao())
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
    }

    /** Serves every source's canned detail response by path. */
    private fun pathDispatcher() = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            val body = when {
                path.startsWith("/audiobooks/") -> LIBRIVOX_FEED_JSON
                path.startsWith("/metadata/ia1") -> IA_METADATA_JSON
                path.startsWith("/api/items/abs1") -> ABS_ITEM_JSON
                path.startsWith("/ajax/player/token") ->
                    """{"token":"dGVzdHRva2Vu","sMsgTitle":"","sMsg":"","bStateError":false}"""
                path.startsWith("/ajax/b/akniga1") -> testAsset("akniga/bookdata_nohls.json")
                path.startsWith("/book/akniga1") -> securityKeyAndJsonLdPage()
                path.startsWith("/book/most-trollejj") -> testAsset("knigavuhe/book_most_trolley.html")
                else -> return MockResponse().setResponseCode(404)
            }
            return MockResponse().setResponseCode(200).setBody(body)
        }
    }

    private fun testAsset(relative: String): String =
        testContext.assets.open(relative).bufferedReader().use { it.readText() }

    /** The akniga referer page: security key for the token flow + JSON-LD metadata. */
    private fun securityKeyAndJsonLdPage() = """
        <html><head>
        <script>var LIVESTREET_SECURITY_KEY = 'fef6c10df2ec1c3527051208f2be5f1a';</script>
        <script type="application/ld+json">
        {"@type":"Book","name":"Akniga Book","author":{"name":"Akniga Author"},"genre":"Фантастика","description":"desc","image":"cover.jpg"}
        </script>
        </head><body></body></html>
    """.trimIndent()

    private val onlineMonitor = object : NetworkMonitor {
        override val isOnline = kotlinx.coroutines.flow.flowOf(true)
        override val isOnWifiFlow = kotlinx.coroutines.flow.flowOf(true)
        override fun isCurrentlyOnline() = true
        override fun isOnWifi() = true
    }

    // --- Seeding: the user-owned state the re-cache must preserve ---

    private fun downloadedFile(chapterId: String): File =
        File(targetContext.cacheDir, "contract-$chapterId.mp3").apply { writeBytes(ByteArray(16) { 7 }) }

    private fun seedUserOwned(
        bookId: String,
        source: String,
        downloadedChapterIds: List<String>,
        staleDownloadedChapterIds: List<String>,
    ) = runBlocking {
        database.bookDao().cacheMetadata(
            BookEntity(
                id = bookId,
                source = source,
                title = "Cached Title",
                author = "Cached Author",
                genre = null,
                description = null,
                coverUrl = null,
                durationMs = null,
                sourceUrl = server.url("/book/$bookId/").toString(),
                isBookmarked = true,
                isPinned = true,
                lastPlayedAt = 999L,
                cachedAt = 50L,
                workKey = "wk:seed",
                firstSeenAt = 111L,
            ),
        )
        (downloadedChapterIds + staleDownloadedChapterIds).forEachIndexed { index, chapterId ->
            database.chapterDao().insertOrIgnore(
                ChapterEntity(
                    id = chapterId,
                    bookId = bookId,
                    bookSource = source,
                    position = index + 1,
                    title = "Stored $chapterId",
                    audioUrl = "https://stored.example/$chapterId.mp3",
                    durationMs = 1000L,
                ),
            )
            database.chapterDao().updateDownloadStatus(
                chapterId, bookId, source, true, downloadedFile(chapterId).absolutePath, 777L,
            )
        }
    }

    /** The shared contract assertions, run for every source. */
    private fun assertUserOwnedSurvived(
        bookId: String,
        source: String,
        downloadedChapterId: String,
        staleDownloadedChapterId: String,
        refreshedTitle: String,
    ) = runBlocking {
        val book = database.bookDao().getById(bookId, source)!!
        assertTrue("bookmark survives", book.isBookmarked)
        assertTrue("pin survives", book.isPinned)
        assertEquals("last-played survives", 999L, book.lastPlayedAt)
        assertEquals("the enrichment work key survives a null incoming value", "wk:seed", book.workKey)
        assertEquals("first-seen survives", 111L, book.firstSeenAt)
        assertEquals("metadata still refreshes", refreshedTitle, book.title)
        assertTrue(
            "cached_at is refreshed by the load (was seeded at 50)",
            (book.cachedAt ?: 0L) > 50L,
        )

        val downloaded = database.chapterDao().getChapter(downloadedChapterId, bookId, source)!!
        assertTrue("the download flag survives the chapter refresh", downloaded.isDownloaded)
        assertEquals(
            "the local path survives the chapter refresh",
            downloadedFile(downloadedChapterId).absolutePath,
            downloaded.localPath,
        )
        assertEquals(777L, downloaded.downloadedAt)

        val stale = database.chapterDao().getChapter(staleDownloadedChapterId, bookId, source)!!
        assertTrue("the downloaded stale row stays for the reconciler", stale.isDownloaded)
    }

    private fun freshFileIntact(chapterId: String): Boolean =
        downloadedFile(chapterId).let { it.exists() && it.length() == 16L }

    // --- One test per source ---

    @Test
    fun librivoxDetailsPreserveUserOwnedData() = runBlocking {
        seedUserOwned("libri1", "LIBRIVOX", listOf("s1"), listOf("s9"))
        val api = retrofit<LibriVoxApi>()
        val repo = LibriVoxBookRepository(
            api, database.bookDao(), database.chapterDao(), bookCache,
            database.searchCacheDao(), onlineMonitor, json, FakeHolder.settingsRepository,
        )
        val details = repo.getBookDetails("libri1", BookSource.LIBRIVOX)
        // The read-back carries exactly the incoming listing: the stale
        // downloaded row stays in the DB but is not shown.
        assertEquals(listOf("s1", "s2"), details.chapters.map { it.id })
        assertTrue(details.chapters.none { it.audioUrl.isBlank() })
        assertUserOwnedSurvived("libri1", "LIBRIVOX", "s1", "s9", "LibriVox Book")
        assertTrue(freshFileIntact("s1"))
    }

    @Test
    fun internetArchiveDetailsPreserveUserOwnedData() = runBlocking {
        seedUserOwned("ia1", "INTERNET_ARCHIVE", listOf("ia1:ia1_64kb.mp3"), listOf("ia1:stale.mp3"))
        val api = retrofit<InternetArchiveApi>()
        val repo = InternetArchiveBookRepository(
            api, database.bookDao(), database.chapterDao(), bookCache, onlineMonitor,
            FakeHolder.settingsRepository, json, targetContext,
        )
        val details = repo.getBookDetails("ia1", BookSource.INTERNET_ARCHIVE)
        // Only the incoming chapter is visible: the stale downloaded row
        // (ia1:stale.mp3) stays in the DB but is NOT in the returned details.
        assertEquals(listOf("ia1:ia1_64kb.mp3"), details.chapters.map { it.id })
        assertUserOwnedSurvived("ia1", "INTERNET_ARCHIVE", "ia1:ia1_64kb.mp3", "ia1:stale.mp3", "IA Book")
        assertTrue(freshFileIntact("ia1:ia1_64kb.mp3"))
    }

    @Test
    fun aknigaDetailsPreserveUserOwnedData() = runBlocking {
        seedUserOwned("akniga1", "AKNINGA", listOf("akniga1-ch0"), listOf("akniga1-ch9"))
        val base = server.url("/").toString().trimEnd('/')
        val client = AknigaHttpClient(AknigaCrypto(), json, base, okhttp3.OkHttpClient())
        val repo = AknigaBookRepository(
            AknigaScraper(client, json), client, database.bookDao(),
            database.chapterDao(), bookCache, database.searchCacheDao(), json,
        )
        val details = repo.getBookDetails("akniga1", BookSource.AKNINGA)
        assertEquals(listOf("akniga1-ch0"), details.chapters.map { it.id })
        assertNotNull("the audio url decrypted from the fixture", details.chapters[0].audioUrl)
        assertUserOwnedSurvived("akniga1", "AKNINGA", "akniga1-ch0", "akniga1-ch9", "Akniga Book")
        assertTrue(freshFileIntact("akniga1-ch0"))
    }

    @Test
    fun knigavuheDetailsPreserveUserOwnedData() = runBlocking {
        seedUserOwned(
            "most-trollejj", "KNIGAVUHE",
            listOf("most-trollejj-tr1647865"),
            listOf("most-trollejj-tr9999"),
        )
        val base = server.url("/").toString().trimEnd('/')
        val client = KnigavuheHttpClient(base, okhttp3.OkHttpClient())
        val repo = KnigavuheBookRepository(
            KnigavuheScraper(client, json, base), client, database.bookDao(),
            database.chapterDao(), bookCache, database.searchCacheDao(), json,
            org.readaloud.app.data.repository.KnigavuheSearchPageMemo(),
        )
        val details = repo.getBookDetails("most-trollejj", BookSource.KNIGAVUHE)
        assertEquals(
            "the returned details carry exactly the incoming listing",
            listOf("most-trollejj-tr1647865", "most-trollejj-tr1647866", "most-trollejj-tr1647867"),
            details.chapters.map { it.id },
        )
        assertUserOwnedSurvived(
            "most-trollejj", "KNIGAVUHE",
            "most-trollejj-tr1647865", "most-trollejj-tr9999", "Мост троллей",
        )
        assertTrue(freshFileIntact("most-trollejj-tr1647865"))
    }

    @Test
    fun absDetailsPreserveUserOwnedData() = runBlocking {
        seedUserOwned("abs1", "ABS_SERVER", listOf("abs1-1"), listOf("abs1-9"))
        val dataStore = InMemoryPreferencesDataStore()
        kotlinx.coroutines.runBlocking {
            dataStore.updateData {
                it.toMutablePreferences().apply {
                    this[stringPreferencesKey("abs_url")] = server.url("/").toString()
                }
            }
        }
        val tokenHolder = AbsTokenHolder()
        val hostHolder = AbsHostHolder()
        val secretStore = SecureSecretStore(dataStore, AndroidSecretCipher())
        val api = retrofit<AbsApi>()
        val client = AbsClient(api, json, dataStore, tokenHolder, hostHolder, secretStore)
        val bootstrap = AbsSessionBootstrap(tokenHolder, hostHolder, secretStore, dataStore)
        val manager = AbsConnectionManager(
            client, bootstrap, FakeHolder.settingsRepository, tokenHolder, hostHolder, secretStore, dataStore,
        )
        val repo = AbsBookRepository(
            client, manager, FakeHolder.settingsRepository, database.bookDao(),
            database.chapterDao(), bookCache,
            org.readaloud.app.data.repository.RoomSeriesRepository(
                database.seriesDao(), database.workStateDao(),
            ),
        )
        val details = repo.getBookDetails("abs1", BookSource.ABS_SERVER)
        assertEquals(
            "the returned details carry exactly the incoming listing",
            listOf("abs1-1", "abs1-2"),
            details.chapters.map { it.id },
        )
        assertUserOwnedSurvived("abs1", "ABS_SERVER", "abs1-1", "abs1-9", "ABS Book")
        assertTrue(freshFileIntact("abs1-1"))
    }

    // --- Response payloads (recorded shapes, minimised) ---

    private inline fun <reified T> retrofit(): T =
        Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(T::class.java)

    private companion object {
        val LIBRIVOX_FEED_JSON = """
            {"books":[{"id":"libri1","title":"LibriVox Book","language":"English",
              "authors":[{"first_name":"New","last_name":"Author"}],
              "sections":[
                {"id":"s1","section_number":"1","title":"Part 1","listen_url":"https://example.test/s1.mp3","playtime":"600"},
                {"id":"s2","section_number":"2","title":"Part 2","listen_url":"https://example.test/s2.mp3","playtime":"600"}]}]}
        """.trimIndent().replace("\n", "")

        val IA_METADATA_JSON = """
            {"metadata":{"identifier":"ia1","title":"IA Book","creator":"IA Author","language":"eng"},
             "files":[{"name":"ia1_64kb.mp3","format":"64Kbps MP3","size":"100","length":"600"}]}
        """.trimIndent().replace("\n", "")

        val ABS_ITEM_JSON = """
            {"id":"abs1","libraryId":"lib1","addedAt":123,
             "media":{"metadata":{"title":"ABS Book","authorName":"ABS Author"},
              "tracks":[{"ino":1,"index":0,"metadata":{"title":"Part 1"}},
                        {"ino":2,"index":1,"metadata":{"title":"Part 2"}}]}}
        """.trimIndent().replace("\n", "")
    }
}
