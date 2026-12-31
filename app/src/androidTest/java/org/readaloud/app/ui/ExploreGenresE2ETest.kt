// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.local.prefs.AndroidSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.remote.abs.AbsApi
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
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.search.SearchTags
import retrofit2.Retrofit

/**
 * E2E: the Explore Genres lane (unified catalogue design 5.1). The lane offers
 * the federated vocabulary union - every chip is a real filter for at least
 * one enabled source - and a chip click runs the federated genre search in
 * Discover, which routes the genre only to the sources carrying it.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class ExploreGenresE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // Home starts reading the feed and charts when the activity is created.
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

    @Test
    fun librivoxGenreChipHandsOffToTheSearchChipBar() {
        // Default resolution on the test device (en locale): LibriVox.
        composeRule.awaitTag("home.shelves")
        composeRule.onNodeWithTag("home.shelves").performScrollToKey("explore_genres")
        composeRule.awaitTag(HomeTags.GENRE_LANE)
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${HomeTags.GENRE_CHIP}.Drama")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${HomeTags.GENRE_CHIP}.Drama").performClick()
        // The search tab opens with the genre selected; the chip bar is the
        // source's own filter vocabulary.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.GENRE_CHIP}.Drama")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.GENRE_CHIP}.Drama").assertIsSelected()
    }

    @Test
    fun serverGenreChipRunsTheFederatedGenreSearch() {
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
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val body = when {
                    path.contains("/filterdata") ->
                        """{"languages":[],"genres":["Fantasy","Drama"],"bookCount":2,"authorCount":1,"seriesCount":0}"""
                    // F3.5: the filter value is base64- then URL-encoded inside
                    // AbsClient.items ("Fantasy" -> "RmFudGFzeQ==" -> "RmFudGFzeQ%3D%3D").
                    path.contains("filter=genres.RmFudGFzeQ%3D%3D") ->
                        """{"results":[{"id":"li7","media":{"metadata":{"title":"Fantasy Book","authorName":"Author Two"}}}],"total":1,"limit":50,"page":0}"""
                    else -> """{"results":[],"total":0,"limit":20,"page":0}"""
                }
                return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
            }
        }
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = server.url("/").toString(),
            absUsername = "test-user",
            absLibraryId = "lib1",
            // Unified catalogue: only the server is enabled, so its own
            // genre vocabulary is the lane's whole union.
            enabledSources = listOf("ABS_SERVER"),
        )

        composeRule.awaitTag("home.shelves")
        composeRule.onNodeWithTag("home.shelves").performScrollToKey("explore_genres")
        composeRule.awaitTag(HomeTags.GENRE_LANE)
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.GENRE_CHIP}.Fantasy")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${HomeTags.GENRE_CHIP}.Fantasy").performClick()
        // Federated genre search (design 5.1): Discover opens with the genre
        // selected. F7.10: the hand-off opens the field, so the FIELD tag is
        // the tab's visible control (the open icon only shows while closed).
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.waitUntil(timeoutMillis = 8000) {
            FakeHolder.bookRepository.searchQueries.any {
                it.source == BookSource.ABS_SERVER && it.genre == "Fantasy"
            }
        }
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.GENRE_CHIP}.Fantasy")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }
}