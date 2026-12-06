package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.data.repository.InternetArchiveBookRepository
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.ui.screens.search.SearchTags
import androidx.room.Room
import retrofit2.Retrofit

/**
 * E2E: the Internet Archive source (Phase 14). The repository is built locally
 * against MockWebServer (the manifest is read from the real app assets, which
 * approve the librivoxaudio collection), wired in as the fake router's IA
 * delegate. Verifies the source is browsable and that the language preference is
 * sent to IA as its native ISO 639-2 code, not the normalised tag.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class InternetArchiveE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var server: MockWebServer

    // A minimal advancedsearch response in the real IA shape (embedded because the
    // androidTest source set cannot read the host-side recorded fixtures).
    private val iaSearchBody =
        """{"response":{"numFound":2,"start":0,"docs":[""" +
            """{"identifier":"ia_book_1","title":"Jamestown and Her Neighbors","creator":"Jane E. Davis","language":"eng","year":2025},""" +
            """{"identifier":"ia_book_2","title":"Die Verwandlung","creator":"Franz Kafka","language":"deu","year":1915}""" +
            "]}}"

    private val alwaysOnline = object : NetworkMonitor {
        override val isOnline = flowOf(true)
        override fun isCurrentlyOnline(): Boolean = true
        override fun isOnWifi(): Boolean = true
    }

    @Before
    fun setup() {
        FakeHolder.reset()
        server = MockWebServer()
        // A dispatcher is robust against how many browse requests the UI fires; a
        // single enqueued response let a late request hang the list (the ABS lesson).
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                MockResponse().setBody(iaSearchBody).setHeader("Content-Type", "application/json")
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun iaRepo(): org.readaloud.app.domain.repository.BookRepository {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, ReadAloudDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val json = Json { ignoreUnknownKeys = true }
        val ok = OkHttpClient.Builder().build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(ok)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(InternetArchiveApi::class.java)
        return InternetArchiveBookRepository(
            api = api,
            bookDao = db.bookDao(),
            chapterDao = db.chapterDao(),
            networkMonitor = alwaysOnline,
            settingsRepository = FakeHolder.settingsRepository,
            context = context,
            json = json,
        )
    }

    private fun goToSearch() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag(SearchTags.SOURCE_MENU)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun internetArchiveSourceIsAlwaysOfferedAndBrowses() {
        // IA needs no configuration (unlike the server source), so it is in the
        // dropdown even with an empty settings state.
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.SOURCE_MENU).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("${SearchTags.SOURCE_MENU_ITEM}.INTERNET_ARCHIVE")
                .fetchSemanticsNodes().isNotEmpty()
        }
        FakeHolder.bookRepository.iaDelegate = iaRepo()
        composeRule.onNodeWithTag("${SearchTags.SOURCE_MENU_ITEM}.INTERNET_ARCHIVE").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_book_1")
                .fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithTag(SearchTags.ERROR_TEXT).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Jamestown and Her Neighbors").assertExists()
    }

    @Test
    fun languagePreferenceIsSentToIAAsIso6392() {
        // The user's preferred tag "de" must become IA's native "ger" in the query,
        // never the normalised tag (plan risk F1 / DESIGN.md language filtering).
        FakeHolder.settingsRepository.state.value = AppSettings(preferredLanguages = listOf("de"))
        FakeHolder.bookRepository.iaDelegate = iaRepo()
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.SOURCE_MENU).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("${SearchTags.SOURCE_MENU_ITEM}.INTERNET_ARCHIVE")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.SOURCE_MENU_ITEM}.INTERNET_ARCHIVE").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_book_1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        val request = server.takeRequest()
        val q = request.requestUrl?.queryParameter("q").orEmpty()
        assertTrue("query should carry IA's native language code, got: $q", q.contains("language:ger"))
        assertTrue("query must not carry the normalised tag as a language code, got: $q", !q.contains("language:de "))
    }
}