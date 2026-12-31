// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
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
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.hasHomeShelf
import org.readaloud.app.testing.scrollToHomeShelf
import org.readaloud.app.ui.screens.home.HomeTags
import retrofit2.Retrofit

/**
 * E2E: the Continue Your Series shelf (plan Task 13.4). Followed series are
 * fetched through the server's own sequence-ordered filter; the shelf plans one
 * eligible next instalment per series, suppresses the series the listener is
 * already inside, and skips/undoes explicitly. Fixtures here cover the missing
 * fourth instalment shape (partial knowledge), finished-instalment skipping,
 * current-book suppression, and provider-scoped identity.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class ContinueSeriesE2ETest {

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

    private fun wireEntitySearch() {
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
        // The series filter serves instalments 1..3; volume 2 is the next one
        // to plan once volume 1 is finished.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                // F3.5: the filter value is base64- then URL-encoded inside
                // AbsClient.items ("s1" -> "czE=" -> "czE%3D").
                val body = if (path.contains("filter=series.czE%3D")) {
                    """
                    {"results":[
                      {"id":"li1","media":{"metadata":{"title":"Volume One","authorName":"Author One","series":[{"id":"s1","name":"Test Series","sequence":"1"}]}}},
                      {"id":"li2","media":{"metadata":{"title":"Volume Two","authorName":"Author One","series":[{"id":"s1","name":"Test Series","sequence":"2"}]}}},
                      {"id":"li3","media":{"metadata":{"title":"Volume Three","authorName":"Author One","series":[{"id":"s1","name":"Test Series","sequence":"3"}]}}}
                    ],"total":3,"limit":50,"page":0}
                    """.trimIndent()
                } else {
                    """{"results":[],"total":0,"limit":20,"page":0}"""
                }
                return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
            }
        }
    }

    private fun configureAbs() {
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = server.url("/").toString(),
            absLibraryId = "lib1",
        )
    }

    private fun seedFollow() {
        runBlocking {
            FakeHolder.followRepository.follow(
                FollowEntityType.SERIES, BookSource.ABS_SERVER, "s1", "Test Series",
            )
        }
    }

    @Test
    fun followedSeriesShowsNextUnfinishedInstalment() {
        configureAbs()
        wireEntitySearch()
        // Volume 1 is finished: the lane must point at volume 2, never at a
        // finished instalment and never beyond the known list.
        val book1 = Book(id = "li1", source = BookSource.ABS_SERVER, title = "Volume One", author = "Author One")
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book1,
                position = PlaybackPosition("li1", BookSource.ABS_SERVER, "li1-ch1", 60_000, System.currentTimeMillis()),
                chapterIndex = 0,
                chapterCount = 1,
                progressFraction = 1f,
                isFinished = true,
            ),
        )
        seedFollow()

        composeRule.scrollToHomeShelf("CONTINUE_SERIES")
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_SERIES")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li2")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li2").assertExists()
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li1").assertDoesNotExist()
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li3").assertDoesNotExist()
    }

    @Test
    fun removedFinishedInstalmentStaysFinishedForThePlanner() {
        // Continue-listing removal design 4.2 (UNCHANGED by contract): the
        // planner's finished set sees removed books - a removed FINISHED
        // instalment IS finished; excluding it would re-plan it as "the next
        // instalment" (the review's re-appearance bug).
        configureAbs()
        wireEntitySearch()
        val book1 = Book(id = "li1", source = BookSource.ABS_SERVER, title = "Volume One", author = "Author One")
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book1,
                position = PlaybackPosition(
                    "li1", BookSource.ABS_SERVER, "li1-ch1", 60_000, System.currentTimeMillis(),
                    removedAt = System.currentTimeMillis(),
                ),
                chapterIndex = 0,
                chapterCount = 1,
                progressFraction = 1f,
                isFinished = true,
            ),
        )
        seedFollow()

        composeRule.scrollToHomeShelf("CONTINUE_SERIES")
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_SERIES")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li2")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // The plan still points at volume 2; the removed volume 1 stays out.
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li2").assertExists()
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li1").assertDoesNotExist()
    }

    @Test
    fun currentBookSuppressesItsSeriesLane() {
        configureAbs()
        wireEntitySearch()
        // The listener is inside the series (most recent position = volume 2):
        // the lane must not duplicate what Continue Listening already shows.
        FakeHolder.playbackRepository.seedPosition(
            PlaybackPosition("li2", BookSource.ABS_SERVER, "li2-ch1", 30_000, System.currentTimeMillis()),
        )
        seedFollow()

        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
        composeRule.mainClock.advanceTimeBy(3_000)
        composeRule.waitForIdle()
        // An off-screen series would also be absent from the composed nodes.
        check(!composeRule.hasHomeShelf("CONTINUE_SERIES")) { "the current series must not be duplicated" }
    }

    @Test
    fun skipHidesTheRowAndUndoRestoresIt() {
        configureAbs()
        wireEntitySearch()
        seedFollow()

        composeRule.scrollToHomeShelf("CONTINUE_SERIES", timeoutMs = 8000)
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // Skip is available in the series card menu.
        composeRule.onNode(hasAnyAncestor(hasTestTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li1")) and
            hasTestTag("feedback.rec:ABS_SERVER:li1")).performScrollTo().performClick()
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li1.skip").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            !composeRule.hasHomeShelf("CONTINUE_SERIES")
        }
        // Reversible: the snackbar's undo action brings the row back.
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.scrollToHomeShelf("CONTINUE_SERIES", timeoutMs = 8000)
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.CARD}.CONTINUE_SERIES.ABS_SERVER.li1")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }
}