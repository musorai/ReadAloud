package org.readaloud.app.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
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
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.entity.EntityTags
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.search.SearchTags
import retrofit2.Retrofit

/**
 * E2E: the Explore Genres lane (Phase 11 subset). The lane offers only the
 * genres the resolved source can actually filter on: LibriVox's verified
 * vocabulary hands off to the search chip bar; the server source opens its
 * genre entity page (the server's own genres.<genre> filter).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class ExploreGenresE2ETest {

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

    @Test
    fun librivoxGenreChipHandsOffToTheSearchChipBar() {
        // Default resolution on the test device (en locale): LibriVox.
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
    fun serverGenreChipOpensTheGenreEntityPage() {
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
        val json = Json { ignoreUnknownKeys = true }
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val client = AbsClient(api, json, dataStore, tokenHolder, secretStore)
        val manager = AbsConnectionManager(
            client, FakeHolder.settingsRepository, tokenHolder, hostHolder, secretStore, dataStore,
        )
        FakeHolder.entitySearchRepository.delegate =
            EntitySearchRepositoryImpl(client, manager, FakeHolder.settingsRepository)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val body = when {
                    path.contains("/filterdata") ->
                        """{"languages":[],"genres":["Fantasy","Drama"],"bookCount":2,"authorCount":1,"seriesCount":0}"""
                    path.contains("filter=genres.Fantasy") ->
                        """{"results":[{"id":"li7","media":{"metadata":{"title":"Fantasy Book","authorName":"Author Two"}}}],"total":1,"limit":50,"page":0}"""
                    else -> """{"results":[],"total":0,"limit":20,"page":0}"""
                }
                return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
            }
        }
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = server.url("/").toString(),
            absLibraryId = "lib1",
            // Unified catalogue: only ABS enabled, so its genre vocabulary
            // backs the lane (transitional single-source resolution).
            enabledSources = listOf("ABS_SERVER"),
        )

        composeRule.awaitTag(HomeTags.GENRE_LANE)
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.GENRE_CHIP}.Fantasy")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${HomeTags.GENRE_CHIP}.Fantasy").performClick()
        // The server filters genres itself: the genre entity page loads through
        // its own filter.
        composeRule.awaitTag(EntityTags.TITLE)
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${EntityTags.BOOK_ROW}.ABS_SERVER.li7")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }
}