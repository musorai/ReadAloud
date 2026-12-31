// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.prefs.AndroidSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.repository.RoomSeriesRepository
import org.readaloud.app.data.remote.abs.AbsApi
import org.readaloud.app.data.remote.abs.AbsBookRepository
import org.readaloud.app.data.remote.abs.AbsClient
import org.readaloud.app.data.remote.abs.AbsConnectionManager
import org.readaloud.app.data.remote.abs.AbsHostHolder
import org.readaloud.app.data.remote.abs.AbsTokenHolder
import org.readaloud.app.data.repository.EntitySearchRepositoryImpl
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.entity.EntityTags
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.series.SeriesDetailTags
import retrofit2.Retrofit
import androidx.room.Room

/**
 * E2E: Phase 12 entity search. The ABS stack is built locally against
 * MockWebServer (same pattern as SearchAbsE2ETest); the app runs on the fake
 * graph with the real entity search wired in as the fake's delegate.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class EntitySearchE2ETest {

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

    private lateinit var server: MockWebServer

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun absStack(): Pair<AbsClient, AbsConnectionManager> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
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
        val json = org.readaloud.app.di.NetworkModule.provideJson()
        val ok = OkHttpClient.Builder().build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(ok)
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

    private fun wireAbsRepositories() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ReadAloudDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val (client, manager) = absStack()
        FakeHolder.bookRepository.absDelegate =
            AbsBookRepository(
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

    /** Path-based dispatcher: /search answers the entity-grouped envelope; filtered /items answers entity books. */
    private fun seedGroups(searchStatus: Int = 200) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/search") && searchStatus != 200 ->
                        MockResponse().setResponseCode(searchStatus)
                    path.contains("/search") -> MockResponse()
                        .setBody(
                            """
                            {"book":[{"libraryItem":{"id":"li1","media":{"metadata":{"title":"Grouped Book","authorName":"Author One"}}}}],
                             "narrators":[],"tags":[],
                             "genres":[{"name":"Fantasy","numItems":4}],
                             "series":[{"series":{"id":"s1","name":"Test Series"},"books":[{"id":"b1"}]}],
                             "authors":[{"id":"a1","name":"Author One","numBooks":2}]}
                            """.trimIndent(),
                        )
                        .setHeader("Content-Type", "application/json")
                    // F3.5: filter values are base64- then URL-encoded inside
                    // AbsClient.items ("a1" -> "YTE%3D", "s1" -> "czE%3D",
                    // "Fantasy" -> "RmFudGFzeQ%3D%3D").
                    path.contains("filter=authors.YTE%3D") -> MockResponse()
                        .setBody(
                            """{"results":[{"id":"li9","media":{"metadata":{"title":"Entity Book","authorName":"Author One","series":[{"id":"s9","name":"Author Series"}]}}}],"total":1,"limit":50,"page":0}""",
                        )
                        .setHeader("Content-Type", "application/json")
                    path.contains("filter=series.czE%3D") -> MockResponse()
                        .setBody(
                            """
                            {"results":[
                              {"id":"li5","media":{"metadata":{"title":"Part One","authorName":"Author One","series":[{"id":"s1","name":"Test Series","sequence":"1"}]}}},
                              {"id":"li6","media":{"metadata":{"title":"Part Two","authorName":"Author One","series":[{"id":"s1","name":"Test Series","sequence":"1.5"}]}}}
                            ],"total":2,"limit":50,"page":0}
                            """.trimIndent(),
                        )
                        .setHeader("Content-Type", "application/json")
                    path.contains("filter=genres.RmFudGFzeQ%3D%3D") -> MockResponse()
                        .setBody(
                            """{"results":[{"id":"li7","media":{"metadata":{"title":"Fantasy Book","authorName":"Author Two"}}}],"total":1,"limit":50,"page":0}""",
                        )
                        .setHeader("Content-Type", "application/json")
                    else -> MockResponse()
                        .setBody("""{"results":[],"total":0,"limit":20,"page":0}""")
                        .setHeader("Content-Type", "application/json")
                }
            }
        }
    }

    private fun goToAbsSearch(query: String, searchStatus: Int = 200) {
        // Unified catalogue: isolate the server through enablement (design
        // 4.1). The delegate is wired BEFORE the settings change: the
        // enablement change re-runs discovery immediately and it must reach
        // the MockWebServer-backed repositories.
        wireAbsRepositories()
        seedGroups(searchStatus)
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = server.url("/").toString(),
            absUsername = "test-user",
            absLibraryId = "lib1",
            enabledSources = listOf("ABS_SERVER"),
        )
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput(query)
    }

    @Test
    fun entityChipsRenderAndOpenTheEntityPage() {
        goToAbsSearch("author one")
        // Book results and the entity groups come from the same envelope.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.ENTITY_CHIP}.AUTHOR.ABS_SERVER.a1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.ENTITY_SECTION}.AUTHOR").assertExists()
        composeRule.onNodeWithTag("${SearchTags.ENTITY_SECTION}.SERIES").assertExists()
        composeRule.onNodeWithTag("${SearchTags.ENTITY_SECTION}.GENRE").assertExists()

        composeRule.onNodeWithTag("${SearchTags.ENTITY_CHIP}.AUTHOR.ABS_SERVER.a1").performClick()
        composeRule.awaitTag(EntityTags.TITLE)
        // The page loads through the server's author filter and offers the follow.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${EntityTags.BOOK_ROW}.ABS_SERVER.li9")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // Design 6: the author page exposes the series the provider attributes
        // to these books.
        composeRule.awaitTag(EntityTags.SERIES_SECTION)
        composeRule.onNodeWithTag("${EntityTags.SERIES_ROW}.ABS_SERVER.s9").assertExists()
        composeRule.onNodeWithTag(EntityTags.FOLLOW).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.followRepository.follows.value.size == 1
        }
        val follow = FakeHolder.followRepository.follows.value.single()
        assertEquals("a1", follow.externalId)
        assertEquals("Author One", follow.displayName)
    }

    @Test
    fun genrePageLoadsThroughTheServerGenreFilter() {
        goToAbsSearch("author one")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.ENTITY_CHIP}.GENRE.ABS_SERVER.Fantasy")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.ENTITY_CHIP}.GENRE.ABS_SERVER.Fantasy").performClick()
        composeRule.awaitTag(EntityTags.TITLE)
        composeRule.awaitTag("${EntityTags.BOOK_ROW}.ABS_SERVER.li7")
        // Following a genre is provider-scoped like every other kind.
        composeRule.onNodeWithTag(EntityTags.FOLLOW).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.followRepository.follows.value.size == 1
        }
        val follow = FakeHolder.followRepository.follows.value.single()
        assertEquals("Fantasy", follow.externalId)
        assertEquals(
            org.readaloud.app.domain.model.FollowEntityType.GENRE,
            follow.type,
        )
    }

    @Test
    fun seriesPageShowsVerbatimSequenceLabels() {
        goToAbsSearch("test series")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.ENTITY_CHIP}.SERIES.ABS_SERVER.s1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.ENTITY_CHIP}.SERIES.ABS_SERVER.s1").performClick()
        composeRule.awaitTag(EntityTags.TITLE)
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${EntityTags.BOOK_ROW}.ABS_SERVER.li5")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // The fractional label renders verbatim; nothing is coerced to an int.
        composeRule.onNodeWithText("1 · Part One").assertExists()
        composeRule.onNodeWithText("1.5 · Part Two").assertExists()
    }

    @Test
    fun failingSourceSurfacesTheErrorStateNotZeroMatches() {
        goToAbsSearch("author one", searchStatus = 500)
        // The dispatcher fails /search with 500: the only enabled source
        // fails, so the federated query is an error state with retry - an
        // error, never zero matches (design 7.3).
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag(SearchTags.ERROR_TEXT)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SearchTags.RETRY).assertExists()
    }

    /**
     * F7.10 (M38) route round trip: an entity name carrying "+", "%", "/"
     * and Cyrillic survives the Entity route's Uri.encode and Navigation's
     * single argument decode verbatim - the page title shows the exact name
     * (no "+"-to-space corruption, no decode throw on the trailing "%").
     */
    @Test
    fun entityRouteRoundTripsSpecialCharacters() {
        val nastyName = "Тест+50% / Автор"
        wireAbsRepositories()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val body = if (path.contains("/search")) {
                    """
                    {"book":[],"narrators":[],"tags":[],"genres":[],"series":[],
                     "authors":[{"id":"a9","name":"$nastyName","numBooks":1}]}
                    """.trimIndent()
                } else {
                    """{"results":[],"total":0,"limit":20,"page":0}"""
                }
                return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
            }
        }
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = server.url("/").toString(),
            absUsername = "test-user",
            absLibraryId = "lib1",
            enabledSources = listOf("ABS_SERVER"),
        )
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("nasty")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.ENTITY_CHIP}.AUTHOR.ABS_SERVER.a9")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.ENTITY_CHIP}.AUTHOR.ABS_SERVER.a9").performClick()
        composeRule.awaitTag(EntityTags.TITLE)
        composeRule.onNodeWithText(nastyName).assertExists()
    }

    /**
     * F7.11 route round trip: the SeriesDetail route's seriesId and
     * seriesName carrying "+", "%" and Cyrillic survive BookDetail's series
     * row -> createRoute -> Navigation's single argument decode verbatim -
     * the page title shows the exact name and the provider listing opens
     * with its books.
     */
    @Test
    fun seriesDetailRouteRoundTripsSpecialCharacters() {
        val nastySeriesId = "sr+100%"
        val nastySeriesName = "Серия 50%+1"
        val holder = org.readaloud.app.domain.model.Book(
            id = "abs-ser", source = BookSource.ABS_SERVER, title = "Holder Book",
            author = "A", seriesId = nastySeriesId, seriesName = nastySeriesName,
            seriesPosition = "2.",
        )
        FakeHolder.bookRepository.perSourceSearch = mapOf(BookSource.ABS_SERVER to listOf(holder))
        FakeHolder.bookRepository.detailsToReturn = org.readaloud.app.domain.model.BookDetails(
            book = holder,
            chapters = org.readaloud.app.testing.fakeChapters(holder.id, BookSource.ABS_SERVER),
        )
        FakeHolder.entitySearchRepository.seriesBooks = { target ->
            // The route args arrived decoded exactly once: the listing is
            // requested for THIS series id, not a corrupted one.
            org.junit.Assert.assertEquals(nastySeriesId, target.id)
            org.junit.Assert.assertEquals(nastySeriesName, target.name)
            listOf(
                org.readaloud.app.domain.model.Book(
                    id = "sb1", source = BookSource.ABS_SERVER, title = "Series Book One",
                    author = "A", seriesId = nastySeriesId, seriesName = nastySeriesName,
                ),
                org.readaloud.app.domain.model.Book(
                    id = "sb2", source = BookSource.ABS_SERVER, title = "Series Book Two",
                    author = "A", seriesId = nastySeriesId, seriesName = nastySeriesName,
                ),
            )
        }
        // The ABS source is discovery-eligible with its configured account;
        // every fetch below runs on the fake graph (no server traffic).
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = "http://abs.local/",
            absUsername = "test-user",
            enabledSources = listOf("ABS_SERVER"),
        )

        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("holder")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.ABS_SERVER.abs-ser")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.ABS_SERVER.abs-ser").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)

        // The detail's series row opens the SeriesDetail route.
        composeRule.onNodeWithTag(BookDetailTags.SERIES).performClick()
        composeRule.awaitTag(SeriesDetailTags.TITLE)
        composeRule.onNodeWithText(nastySeriesName).assertExists()
        composeRule.awaitTag("${SeriesDetailTags.BOOK_ROW}.ABS_SERVER.sb1")
        composeRule.onNodeWithTag("${SeriesDetailTags.BOOK_ROW}.ABS_SERVER.sb2").assertExists()
    }
}