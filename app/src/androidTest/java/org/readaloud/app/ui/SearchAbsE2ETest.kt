// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
import org.junit.Assert.assertFalse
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
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.search.SearchTags
import retrofit2.Retrofit
import androidx.room.Room

/**
 * E2E: the Audiobookshelf source in the unified catalogue (design 4.1/7):
 * an unconfigured server is not discovery-eligible, a configured server is
 * federated like any other enabled source (tests isolate it by enabling only
 * it), browse renders server items, and a dead server surfaces the error.
 *
 * The ABS client stack is built locally against MockWebServer (no Hilt
 * injection in the test class); the app under test still runs on the fake
 * repository graph, with this real repository wired in as the ABS delegate.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class SearchAbsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var server: MockWebServer

    @Before
    fun setup() {
        FakeHolder.reset()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun configuredRepo(): org.readaloud.app.domain.repository.BookRepository {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ReadAloudDatabase::class.java)
            .allowMainThreadQueries()
            .build()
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
        // The PRODUCTION Json config (NetworkModule): the fixtures carry the
        // server's unquoted/quoted ino values, which parse as strings only
        // under the lenient production config (A4).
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
        return AbsBookRepository(
            client, manager, FakeHolder.settingsRepository, db.bookDao(), db.chapterDao(),
            org.readaloud.app.data.local.RoomBookCache(db, db.bookDao(), db.chapterDao()),
            RoomSeriesRepository(db.seriesDao(), db.workStateDao()),
        )
    }

    private fun seedCannedItems() {
        // Path-based dispatcher: BOTH the Home feed and the Discover tab fire
        // a browse query at the server (two view models), and a queued single
        // response let one request hang. Every /items request gets the
        // canned envelope instead.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val body = if (path.contains("/items")) {
                    """{"results":[{"id":"li1","media":{"metadata":{"title":"Server Book One","authorName":"Author S"},"tracks":[{"ino":1,"index":0}]}},{"id":"li2","media":{"metadata":{"title":"Server Book Two","authorName":"Author T"},"tracks":[{"ino":2,"index":0}]}}],"total":2,"limit":20,"page":0}"""
                } else {
                    """{"results":[],"total":0,"limit":20,"page":0}"""
                }
                return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
            }
        }
    }

    @Test
    fun sourceDialogHidesUnconfiguredServer() {
        // Design 4.1: discovery eligibility needs a configured server; the
        // source facet dialog only offers eligible sources.
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        composeRule.awaitTag(SearchTags.FILTER_SOURCES)
        composeRule.onNodeWithTag(SearchTags.FILTER_SOURCES).performClick()
        composeRule.awaitTag(SearchTags.SOURCE_DIALOG)
        assertFalse(
            composeRule.onAllNodesWithTag("${SearchTags.SOURCE_TOGGLE}.ABS_SERVER")
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun configuredSourceBrowsesServerAndHidesChips() {
        // Isolating the server source through enablement (design 4.1): with
        // only ABS enabled, the federated browse queries the server alone.
        // The delegate is wired first: the enablement change re-runs the
        // browse immediately, and it must reach the MockWebServer repository.
        FakeHolder.bookRepository.absDelegate = configuredRepo()
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = server.url("/").toString(),
            absUsername = "test-user",
            absLibraryId = "lib1",
            enabledSources = listOf("ABS_SERVER"),
        )
        seedCannedItems()
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        val settled = runCatching {
            composeRule.waitUntil(timeoutMillis = 8000) {
                composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.ABS_SERVER.li1")
                    .fetchSemanticsNodes().isNotEmpty() ||
                    composeRule.onAllNodesWithTag(SearchTags.ERROR_TEXT)
                        .fetchSemanticsNodes().isNotEmpty()
            }
        }
        if (settled.isFailure) {
            println("BROWSE_DEBUG_TREE:" + composeRule.onRoot().printToString())
        }
        composeRule.onNodeWithText("Server Book One").assertExists()
        // The server source is list + search only: no genre/section chip bar.
        assertFalse(
            composeRule.onAllNodesWithTag(SearchTags.GENRE_CHIP_BAR)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun serverSourceQueryReturnsBooks() {
        // v0.0.13 regression: a text query against the server source must return
        // books. The /search endpoint returns the entity-grouped envelope
        // {book:[{libraryItem}],...}, not the items {results} envelope; the old
        // single-path parse returned zero books for every query.
        // The delegate is wired BEFORE the settings change (the established
        // pattern in this file): the enablement change re-runs the browse
        // immediately, and it must reach the MockWebServer-backed repository.
        FakeHolder.bookRepository.absDelegate = configuredRepo()
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = server.url("/").toString(),
            absUsername = "test-user",
            absLibraryId = "lib1",
            enabledSources = listOf("ABS_SERVER"),
        )
        // A path-based dispatcher is robust against how many browse/search requests
        // the UI fires and in what order: any /search gets the entity-grouped
        // envelope, any /items gets the browse envelope. A fixed enqueue queue let a
        // late browse request steal the search response and hang the query on the
        // loading spinner.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = if (request.path.orEmpty().contains("/search")) {
                    """{"book":[{"libraryItem":{"id":"li1","media":{"metadata":{"title":"Searched Server Book","authorName":"Author Q"},"tracks":[{"ino":1,"index":0}]}}}],"narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}"""
                } else {
                    """{"results":[{"id":"li0","media":{"metadata":{"title":"Server Browse Book","authorName":"Author S"}}}],"total":1,"limit":20,"page":0}"""
                }
                return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
            }
        }
        goToSearch()
        // Blank IME submit opens the Results browse surface explicitly.
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        // Browse renders from the items envelope. The fetch is async, so
        // wait for the row like the sibling tests do, then assert the text.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.ABS_SERVER.li0")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Server Browse Book").assertExists()

        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag(SearchTags.FIELD).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Searched")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.ABS_SERVER.li1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Searched Server Book").assertExists()
    }

    @Test
    fun deadServerSurfacesErrorState() {
        // Delegate first: the enablement change re-runs the browse through the
        // real ABS repository, and the server is already dead by then.
        FakeHolder.bookRepository.absDelegate = configuredRepo()
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = server.url("/").toString(),
            absUsername = "test-user",
            absLibraryId = "lib1",
            // Unified catalogue: discovery scope, not a default-source choice.
            enabledSources = listOf("ABS_SERVER"),
        )
        server.shutdown()
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        // No enqueued response and the server is dead: the federated browse
        // fails into the error state (the only enabled source failed, so this
        // is an error, not zero matches).
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(SearchTags.ERROR_TEXT)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SearchTags.RETRY).assertExists()
    }

    private fun goToSearch() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag(SearchTags.OPEN)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }
}