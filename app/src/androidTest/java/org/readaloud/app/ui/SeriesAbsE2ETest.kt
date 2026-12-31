// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.imports.LibraryAudioOption
import org.readaloud.app.data.imports.LibraryFileFormat
import org.readaloud.app.data.imports.LibraryFiles
import org.readaloud.app.data.imports.LibraryHoldingKey
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.data.imports.LibraryImportResult
import org.readaloud.app.data.imports.libraryPersonalOrigin
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.prefs.AndroidSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.remote.abs.AbsApi
import org.readaloud.app.data.remote.abs.AbsBookRepository
import org.readaloud.app.data.remote.abs.AbsClient
import org.readaloud.app.data.remote.abs.AbsConnectionManager
import org.readaloud.app.data.remote.abs.AbsHostHolder
import org.readaloud.app.data.remote.abs.AbsTokenHolder
import org.readaloud.app.data.repository.EntitySearchRepositoryImpl
import org.readaloud.app.data.repository.RoomSeriesRepository
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.series.SeriesDetailTags
import retrofit2.Retrofit
import androidx.room.Room

/**
 * E2E: Phase 13 series detail (plan Task 13.3). The ABS stack runs against
 * MockWebServer; the series page is reached the way a user reaches it: a
 * series link on the book detail. The fake playback repository is seeded for
 * per-recording completion; the series/work-state rows are real Room state.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class SeriesAbsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // F8.5 review round: the reset runs BEFORE the activity launches (order
    // 1 vs 2), so the fresh HomeViewModel fetches THIS test's state instead
    // of the previous test's (a same-identity seed would otherwise be
    // deduped by the follows StateFlow and planned from a stale cache).
    @get:Rule(order = 1)
    val reset = org.readaloud.app.testing.FakeHolderResetRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject lateinit var imports: LibraryImportRepository
    private lateinit var server: MockWebServer
    private lateinit var db: ReadAloudDatabase

    @Before
    fun setup() {
        hiltRule.inject()
        server = MockWebServer()
        server.start()
        db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun absClientAndManager(): Pair<AbsClient, AbsConnectionManager> {
        val dataStore = InMemoryPreferencesDataStore()
        runBlocking {
            dataStore.updateData {
                it.toMutablePreferences().apply {
                    this[stringPreferencesKey("abs_url")] = server.url("/").toString()
                }
            }
        }
        val tokenHolder = AbsTokenHolder()
        val hostHolder = AbsHostHolder()
        val secretStore = SecureSecretStore(dataStore, AndroidSecretCipher())
        val json = org.readaloud.app.di.NetworkModule.provideJson()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val client = AbsClient(api, json, dataStore, tokenHolder, hostHolder, secretStore)
        val bootstrap = org.readaloud.app.data.remote.abs.AbsSessionBootstrap(
            tokenHolder, hostHolder, secretStore, dataStore,
        )
        val manager = AbsConnectionManager(
            client, bootstrap, FakeHolder.settingsRepository, tokenHolder, hostHolder, secretStore, dataStore,
        )
        return client to manager
    }

    private fun wireRepositories() {
        val (client, manager) = absClientAndManager()
        FakeHolder.bookRepository.absDelegate = AbsBookRepository(
            client, manager, FakeHolder.settingsRepository, db.bookDao(), db.chapterDao(),
            org.readaloud.app.data.local.RoomBookCache(db, db.bookDao(), db.chapterDao()),
            RoomSeriesRepository(db.seriesDao(), db.workStateDao()),
        )
        FakeHolder.entitySearchRepository.delegate =
            EntitySearchRepositoryImpl(
                client, manager, FakeHolder.settingsRepository,
                // The Knigavuhe branch never fires in these ABS tests; the
                // handler exists only to satisfy the dispatch constructor.
                org.readaloud.app.testing.KnigavuheTestStack.handler(),
                // The akniga series scraper: never invoked in these ABS tests
                // (the dispatch is explicit), constructed to satisfy the
                // per-source dispatch constructor.
                org.readaloud.app.data.remote.akniga.AknigaScraper(
                    org.readaloud.app.data.remote.akniga.AknigaHttpClient(
                        org.readaloud.app.data.remote.akniga.AknigaCrypto(),
                        kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
                        okhttp3.OkHttpClient(),
                    ),
                    kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
                ),
            )
    }

    /**
     * Dispatcher: the series page's filter, the book detail item, and the
     * browse envelope. The series has instalments 1 and 3 - volume 2 is a
     * whole-number gap, so the page must offer Find Book for it.
     */
    private fun seedSeriesServer(nextPageAttempts: AtomicInteger? = null) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val body = when {
                    nextPageAttempts != null && path.contains("filter=series.czE%3D") -> {
                        if (request.requestUrl?.queryParameter("page") == "1") {
                            if (nextPageAttempts.incrementAndGet() == 1) {
                                return MockResponse().setResponseCode(503)
                            }
                            """{"results":[{"id":"li-series","media":{"metadata":{"title":"Part Two","series":[
                                {"id":"another","name":"Other Series","sequence":"9"},
                                {"id":"s1","name":"Test Series","sequence":"2"}]}}}],"total":2,"limit":1,"page":1}"""
                        } else {
                            """{"results":[{"id":"li1","media":{"metadata":{"title":"Part One","series":[
                                {"id":"s1","name":"Test Series","sequence":"1"}]}}}],"total":2,"limit":1,"page":0}"""
                        }
                    }
                    path.contains("/search") -> """
                        {"book":[{"libraryItem":{"id":"li-series","media":{"metadata":{"title":"Part Two Book","authorName":"Author One","series":[{"id":"s1","name":"Test Series","sequence":"2"}]},"tracks":[{"ino":1,"index":0}]}}}],"narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}
                    """.trimIndent()
                    // F3.5: the filter value is base64- then URL-encoded inside
                    // AbsClient.items ("s1" -> "czE=" -> "czE%3D").
                    path.contains("filter=series.czE%3D") -> """
                        {"results":[
                          {"id":"li1","media":{"metadata":{"title":"Part One","authorName":"Author One","series":[{"id":"s1","name":"Test Series","sequence":"1"}]}}},
                          {"id":"li3","media":{"metadata":{"title":"Part Three","authorName":"Author One","series":[{"id":"s1","name":"Test Series","sequence":"3"}]}}}
                        ],"total":2,"limit":50,"page":0}
                    """.trimIndent()
                    path.contains("/api/items/li-series") -> """
                        {"id":"li-series","media":{"metadata":{"title":"Part Two Book","authorName":"Author One","series":[{"id":"s1","name":"Test Series","sequence":"2"}]}}}
                    """.trimIndent()
                    else -> """
                        {"results":[{"id":"li-series","media":{"metadata":{"title":"Part Two Book","authorName":"Author One","series":[{"id":"s1","name":"Test Series","sequence":"2"}]}}}],"total":1,"limit":20,"page":0}
                    """.trimIndent()
                }
                return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
            }
        }
    }

    private fun openSeriesPageFromBookDetail(nextPageAttempts: AtomicInteger? = null) {
        // Unified catalogue: isolate the server through enablement (design
        // 4.1). The delegates are wired BEFORE the settings change: the
        // enablement change re-runs discovery immediately.
        wireRepositories()
        seedSeriesServer(nextPageAttempts)
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = server.url("/").toString(),
            absUsername = "test-user",
            absLibraryId = "lib1",
            enabledSources = listOf("ABS_SERVER"),
        )
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.ABS_SERVER.li-series")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.ABS_SERVER.li-series").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        // The series label carries the provider's position verbatim.
        composeRule.onNodeWithText("Test Series · 2").assertExists()
        composeRule.onNodeWithTag(BookDetailTags.SERIES).performClick()
        composeRule.awaitTag(SeriesDetailTags.TITLE)
    }

    @Test
    fun finishedImportedEbookAndAudiobookOfferNextWithoutAFollow() {
        val settings = AppSettings(
            absUrl = server.url("/").toString(), absUsername = "test-user",
            absLibraryId = "lib1", enabledSources = listOf("ABS_SERVER"),
        )
        val source = BookSource.ABS_SERVER
        val books = (1..3).map { number ->
            Book("mixed-$number", source, "Mixed volume $number", "Author One",
                seriesId = "mixed-series", seriesName = "Mixed series", seriesPosition = number.toString())
        }
        FakeHolder.entitySearchRepository.seriesBooks = { target ->
            if (target.id == "mixed-series") books else emptyList()
        }
        FakeHolder.settingsRepository.state.value = settings
        val archive = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("Digital.Content.Ownership/book.json"))
                zip.write("""{
                    "resource":{"resourceType":"KindleEBook","ASIN":"B09SERIES1","Product Name":"Mixed volume 1","Author":"Author One"},
                    "rights":[{"rightStatus":"Active","origin":{"originType":"Purchase"}}]
                }""".trimIndent().toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("Reading Insights/UserUniqueTitlesCompleted.csv"))
                zip.write("ASIN,Date\nB09SERIES1,2025-01-01".toByteArray())
                zip.closeEntry()
            }
        }
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = runBlocking { LibraryFiles.parse(archive.toByteArray().inputStream(), cache) }
        val key = LibraryHoldingKey(LibraryFileFormat.KINDLE, "", "id:B09SERIES1")
        val batch = runBlocking {
            val preview = imports.preview(file, file.defaultMapping)
            val saved = imports.commit(file, file.defaultMapping, preview) as LibraryImportResult.Saved
            imports.setLinkedRecording(key, LibraryAudioOption(
                books[0].id, source, books[0].title, null, seriesId = "mixed-series",
                seriesName = "Mixed series", account = libraryPersonalOrigin(settings),
            ))
            saved.batchId
        }
        try {
            FakeHolder.playbackRepository.continueItems.value = listOf(ContinueItem(
                book = books[1], position = PlaybackPosition(books[1].id, source, "chapter", 60_000, System.currentTimeMillis()),
                chapterIndex = 0, chapterCount = 1, progressFraction = 1f, isFinished = true,
            ))
            composeRule.awaitTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.mixed-3")
            composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.mixed-1").assertDoesNotExist()
            org.junit.Assert.assertTrue(FakeHolder.followRepository.follows.value.isEmpty())
        } finally {
            runBlocking {
                imports.setLinkedRecording(key, null)
                imports.undo(batch)
            }
        }
    }

    @Test
    fun seriesPageShowsOrderAndEvidencedGap() {
        openSeriesPageFromBookDetail()
        // Ordered rows, position labels verbatim.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SeriesDetailTags.BOOK_ROW}.ABS_SERVER.li1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("1 · Part One").assertExists()
        composeRule.onNodeWithText("3 · Part Three").assertExists()
        // Whole-number gap 1..3: volume 2 is missing, and Find Book is offered.
        composeRule.onNodeWithTag(SeriesDetailTags.MISSING_SECTION).assertExists()
        composeRule.onNodeWithTag("${SeriesDetailTags.FIND_BOOK}.2").assertExists()
    }

    @Test
    fun seriesLoadsTheNextPageOnDemandAndRetriesWithoutLosingRows() {
        val attempts = AtomicInteger()
        openSeriesPageFromBookDetail(attempts)
        composeRule.awaitTag(SeriesDetailTags.LOAD_MORE)
        assertEquals(0, attempts.get())
        composeRule.onNodeWithTag(SeriesDetailTags.LOAD_MORE).performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, attempts.get())
        composeRule.onNodeWithText("1 · Part One").assertExists()
        composeRule.onNodeWithTag(SeriesDetailTags.LOAD_MORE).performClick()
        val secondRow = "${SeriesDetailTags.BOOK_ROW}.ABS_SERVER.li-series"
        composeRule.awaitTag(secondRow)
        composeRule.onNodeWithTag(SeriesDetailTags.LIST).performScrollToNode(hasTestTag(secondRow))
        composeRule.onNodeWithTag(secondRow).assertIsSelected()
        composeRule.onNodeWithText("2 · Part Two").assertExists()
        composeRule.onNodeWithTag(SeriesDetailTags.LOAD_MORE).assertDoesNotExist()
        assertEquals(2, attempts.get())
    }

    @Test
    fun findPrivateSeriesVolumeRequiresFreshApprovalForPublicProviders() {
        openSeriesPageFromBookDetail()
        composeRule.awaitTag("${SeriesDetailTags.FIND_BOOK}.2")
        val settings = FakeHolder.settingsRepository
        settings.state.value = settings.state.value.copy(
            enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.INTERNET_ARCHIVE.name),
            searchExternalServices = true,
        )
        // Let the back-stack Discover genre spotlight absorb the LibriVox enablement before
        // measuring public queries issued from the private lookup screen itself.
        composeRule.waitUntil(timeoutMillis = 8_000) {
            FakeHolder.bookRepository.searchQueries.any {
                it.source == BookSource.LIBRIVOX && it.genre != null
            }
        }
        composeRule.waitForIdle()
        val publicBefore = FakeHolder.bookRepository.searchQueries.size
        val storefrontBefore = FakeHolder.scriptedExternalCatalog.requests.size

        composeRule.onNodeWithTag("${SeriesDetailTags.FIND_BOOK}.2").performClick()
        composeRule.awaitTag(SearchTags.SCOPE_NOTE)
        composeRule.onNodeWithTag(SearchTags.FILTER_SOURCES).assertIsNotEnabled()
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        composeRule.awaitTag(SearchTags.SCOPE_NOTE)

        assertEquals(FakeHolder.bookRepository.searchQueries.toString(), publicBefore, FakeHolder.bookRepository.searchQueries.size)
        assertEquals(storefrontBefore, FakeHolder.scriptedExternalCatalog.requests.size)
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_DISCLOSURE).assertDoesNotExist()

        val lookup = composeRule.onNodeWithTag(SearchTags.PRIVATE_LOOKUP)
        lookup.performClick()
        composeRule.onNodeWithTag(SearchTags.PRIVATE_LOOKUP_APPROVE).assertIsNotEnabled()
        composeRule.onNodeWithTag(SearchTags.PRIVATE_LOOKUP_CANCEL).performClick()
        assertEquals(publicBefore, FakeHolder.bookRepository.searchQueries.size)

        lookup.performClick()
        composeRule.onNodeWithTag("${SearchTags.PRIVATE_LOOKUP_RECIPIENT}.LIBRIVOX").performClick()
        composeRule.onNodeWithTag(SearchTags.PRIVATE_LOOKUP_APPROVE).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { FakeHolder.bookRepository.searchQueries.size > publicBefore }
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        composeRule.awaitTag(SearchTags.SCOPE_NOTE)

        val approved = FakeHolder.bookRepository.searchQueries.drop(publicBefore)
        assertEquals(listOf(BookSource.LIBRIVOX to "Test Series 2"), approved.map { it.source to it.query })
        assertEquals(storefrontBefore, FakeHolder.scriptedExternalCatalog.requests.size)
        composeRule.onNodeWithTag(SearchTags.CLOSE).performClick()
        composeRule.awaitTag(SeriesDetailTags.TITLE)
        composeRule.onNodeWithTag("${SeriesDetailTags.FIND_BOOK}.2").assertExists()
    }

    @Test
    fun removedFinishedRecordingKeepsItsSeriesPageState() {
        // Continue-listing removal design 4.2 (UNCHANGED by contract): the
        // series detail page shows recording state, not list membership - a
        // removed FINISHED recording keeps its Finished indicator.
        val book = Book(id = "li1", source = BookSource.ABS_SERVER, title = "Part One", author = "Author One")
        val now = System.currentTimeMillis()
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book,
                position = PlaybackPosition(
                    "li1", BookSource.ABS_SERVER, "li1-ch1", 60_000, now, removedAt = now,
                ),
                chapterIndex = 0,
                chapterCount = 1,
                progressFraction = 1f,
                isFinished = true,
            ),
        )
        openSeriesPageFromBookDetail()
        composeRule.waitUntil(timeoutMillis = 15000) {
            composeRule.onAllNodesWithText("Finished").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun completionIsPerRecordingAndReadElsewhereIsReversible() {
        // Seed a finished recording (per-recording completion, never fabricated).
        val book = Book(id = "li1", source = BookSource.ABS_SERVER, title = "Part One", author = "Author One")
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book,
                position = PlaybackPosition("li1", BookSource.ABS_SERVER, "li1-ch1", 60_000, System.currentTimeMillis()),
                chapterIndex = 0,
                chapterCount = 1,
                progressFraction = 1f,
                isFinished = true,
            ),
        )
        openSeriesPageFromBookDetail()
        // The Finished indicator merges into its row's semantics, so it is
        // asserted by text (the row tag stays the addressable unit).
        composeRule.waitUntil(timeoutMillis = 15000) {
            composeRule.onAllNodesWithText("Finished").fetchSemanticsNodes().isNotEmpty()
        }
        // Work-level mark on another instalment: reversible, separate state.
        composeRule.onNodeWithTag("${SeriesDetailTags.READ_ELSEWHERE}.li3").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${SeriesDetailTags.READ_ELSEWHERE}.li3")
                .fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText("Read elsewhere - tap to undo").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Read elsewhere - tap to undo").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithText("Mark as read elsewhere").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun bookDetailRecordsSeriesMembershipLocally() = runBlocking {
        val (client, manager) = absClientAndManager()
        seedSeriesServer()
        val repository = AbsBookRepository(
            client, manager, FakeHolder.settingsRepository, db.bookDao(), db.chapterDao(),
            org.readaloud.app.data.local.RoomBookCache(db, db.bookDao(), db.chapterDao()),
            RoomSeriesRepository(db.seriesDao(), db.workStateDao()),
        )
        val details = repository.getBookDetails("li-series", BookSource.ABS_SERVER)
        assertEquals("s1", details.book.seriesId)
        assertEquals("2", details.book.seriesPosition)
        // Tracking derived from the cached metadata: the series and the membership.
        val seriesRepository = RoomSeriesRepository(db.seriesDao(), db.workStateDao())
        assertNotNull(seriesRepository.get("ABS_SERVER:s1"))
        val entry = seriesRepository.bookEntry("ABS_SERVER:s1", "li-series", "ABS_SERVER")
        assertNotNull(entry)
        assertEquals("2", entry?.position)
        // An absent book records nothing.
        assertNull(seriesRepository.bookEntry("ABS_SERVER:s1", "nope", "ABS_SERVER"))
    }
}