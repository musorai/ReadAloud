// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
import org.readaloud.app.testing.awaitTag
import org.junit.Assert.assertEquals
import org.readaloud.app.ui.screens.search.SearchTags
import androidx.room.Room
import retrofit2.Retrofit

/**
 * E2E: the Internet Archive source (Phase 14, scope widened 2026-12-06). The
 * repository is built locally against MockWebServer (the manifest is read from
 * the real app assets, which now approve ALL collections plus the documented
 * LibriVox subset), wired in as the fake router's IA delegate. Verifies the
 * source is browsable, the language preference is sent as IA's native ISO
 * 639-2 code - through the UI as a deliberate token search fired by the
 * debounced typing path (never the IME submit action), and focused on the
 * real browse (getNewReleases) branch against a controlled server - and the
 * audio-type chips behave: podcasts filter on IA's subject marker,
 * audiobooks merge tagged-first with untagged audio after.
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

    /** Every q the UI has sent, for clause assertions. Written from
     *  MockWebServer dispatcher threads, read from the test thread. */
    private val capturedQueries = java.util.concurrent.CopyOnWriteArrayList<String>()

    // The query builder uses parentheses and spaces around each language clause.
    private val gerClause = Regex("(?:^|[ (])language:ger(?=[ )]|$)")
    private val standaloneDe = Regex("(?:^|[ (])language:de(?=[ )]|$)")

    private val alwaysOnline = object : NetworkMonitor {
        override val isOnline = flowOf(true)
        override val isOnWifiFlow = kotlinx.coroutines.flow.flowOf(true)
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
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                capturedQueries.add(request.requestUrl?.queryParameter("q").orEmpty())
                return MockResponse().setBody(iaSearchBody).setHeader("Content-Type", "application/json")
            }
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
            bookCache = org.readaloud.app.data.local.RoomBookCache(db, db.bookDao(), db.chapterDao()),
            networkMonitor = alwaysOnline,
            settingsRepository = FakeHolder.settingsRepository,
            context = context,
            json = json,
        )
    }

    private fun goToSearch() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag(SearchTags.OPEN)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun internetArchiveIsFederatedAndBrowses() {
        // Unified catalogue: IA needs no configuration and is offered like any
        // enabled source; isolating it through enablement keeps the federated
        // browse deterministic (the other sources serve fake data).
        // Delegate first: the enablement change re-runs the browse, and it
        // must already reach the MockWebServer-backed repository.
        FakeHolder.bookRepository.iaDelegate = iaRepo()
        FakeHolder.settingsRepository.state.value = AppSettings(
            enabledSources = listOf("INTERNET_ARCHIVE"),
        )
        goToSearch()
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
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
        // The delegate is shared app-wide, so the fixture is SYNCHRONISED with
        // one deliberate query instead of asserting against whatever traffic
        // queues first: the screen opens BEFORE the delegate attaches, and only
        // a query carrying the unique token reaches the German fixture and the
        // submitted-query record. Home lanes and the enablement re-browse fire
        // on the same settings change, carry no term, and land in the generic
        // branch - served, never correlated.
        goToSearch()
        val token = "ia_lang_probe"
        val germanBody =
            """{"response":{"numFound":1,"start":0,"docs":[""" +
                """{"identifier":"ia_ger_probe","title":"Die Donnerfabrik","creator":"Autor Unbekannt","language":"deu","year":1926}""" +
                "]}}"
        // MockWebServer dispatcher threads write, the test thread reads.
        val submittedQueries = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val q = request.requestUrl?.queryParameter("q").orEmpty()
                if (q.contains(token)) {
                    submittedQueries.add(q)
                    return MockResponse().setBody(germanBody).setHeader("Content-Type", "application/json")
                }
                return MockResponse().setBody(iaSearchBody).setHeader("Content-Type", "application/json")
            }
        }
        // Delegate first: the enablement change re-runs the browse, and it
        // must already reach the MockWebServer-backed repository.
        FakeHolder.bookRepository.iaDelegate = iaRepo()
        FakeHolder.settingsRepository.state.value = AppSettings(
            preferredLanguages = listOf("de"),
            enabledSources = listOf("INTERNET_ARCHIVE"),
        )
        // Deliberate search: searchFor types the token into the field and the
        // query fires on the field's debounce (DEBOUNCE_MS, 300ms) - never
        // through the IME submit action.
        searchFor(token)
        // The deliberate query runs the production federated stream, whose
        // per-source budget is SOURCE_TIMEOUT_MS (8s, UnifiedDiscoveryRepository).
        // The wait ends on the row, or on an error ELIGIBLE as this token
        // search's own terminal result: typing cancels the browse job, and
        // the token run clears the error state to Loading BEFORE its request
        // dispatches - so an error visible once the token query has been
        // submitted can only be the token search's own, never a background
        // browse failure. The browse therefore never gates this test.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_ger_probe")
                .fetchSemanticsNodes().isNotEmpty() ||
                (submittedQueries.isNotEmpty() &&
                    composeRule.onAllNodesWithTag(SearchTags.ERROR_TEXT).fetchSemanticsNodes().isNotEmpty())
        }
        // Correlated request/response assertions: ONLY the deliberate query is
        // recorded, so each entry is the search screen's own wire request.
        assertTrue(
            "the token search must have reached IA, submitted: $submittedQueries",
            submittedQueries.isNotEmpty(),
        )
        submittedQueries.forEachIndexed { i, q ->
            assertTrue("query $i must carry the submitted token, got: $q", q.contains(token))
            assertTrue("query $i should carry a standalone language:ger, got: $q", gerClause.containsMatchIn(q))
            assertTrue(
                "query $i must not carry the normalised tag as a language code, got: $q",
                !standaloneDe.containsMatchIn(q),
            )
        }
        // Visible result: the German edition returned for the token renders as
        // the exact row.
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_ger_probe").assertExists()
        composeRule.onNodeWithText("Die Donnerfabrik").assertExists()
    }

    @Test
    fun browseReleasesHonourGermanPreference() {
        // The browse branch (no term) runs the same normalisation: the stored
        // preference flows into getNewReleases' own advancedsearch query. This
        // check is focused OUT of the UI - the real repository against a
        // controlled MockWebServer - so the exact German result and the
        // actual wire query are verified without the federated stream, the
        // screen or the per-source budget.
        FakeHolder.settingsRepository.state.value = AppSettings(preferredLanguages = listOf("de"))
        val browseBody =
            """{"response":{"numFound":1,"start":0,"docs":[""" +
                """{"identifier":"ia_browse_ger","title":"Die Donnerfabrik","creator":"Autor Unbekannt","language":"deu","year":1926}""" +
                "]}}"
        val recordedQueries = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                recordedQueries.add(request.requestUrl?.queryParameter("q").orEmpty())
                return MockResponse().setBody(browseBody).setHeader("Content-Type", "application/json")
            }
        }
        val repo = iaRepo()
        val page = kotlinx.coroutines.runBlocking {
            repo.getNewReleases(
                org.readaloud.app.domain.model.BookSource.INTERNET_ARCHIVE,
                page = 0,
                languageOverride = null, // null = the stored preference decides
            )
        }
        // Exactly one browse request reached the server.
        assertEquals(1, recordedQueries.size)
        // Exact German result, as the Book carries it: the normalised tag and
        // IA's native spelling side by side.
        assertEquals(1, page.books.size)
        val book = page.books.single()
        assertEquals("ia_browse_ger", book.id)
        assertEquals("Die Donnerfabrik", book.title)
        assertEquals("de", book.language)
        assertEquals("deu", book.languageNative)
        // The actual IA query: the boundary-checked ger clause, never a bare de.
        val q = recordedQueries.single()
        assertTrue("browse query should carry a standalone language:ger, got: $q", gerClause.containsMatchIn(q))
        assertTrue(
            "browse query must not carry the normalised tag as a language code, got: $q",
            !standaloneDe.containsMatchIn(q),
        )
    }
    // --- Audio-type chips (owner decision 2026-12-06) ---

    private fun selectIaSource() {
        // Federated isolation (design 4.1): enabling only IA makes it the sole
        // source the unified query composes; no source dropdown is involved.
        // Delegate first: the enablement change re-runs the browse, and it
        // must already reach the MockWebServer-backed repository.
        FakeHolder.bookRepository.iaDelegate = iaRepo()
        FakeHolder.settingsRepository.state.value = AppSettings(
            enabledSources = listOf("INTERNET_ARCHIVE"),
        )
        goToSearch()
    }

    private fun searchFor(query: String) {
        composeRule.awaitTag(SearchTags.OPEN)
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput(query)
    }

    private fun iaDoc(identifier: String, title: String) =
        "{\"identifier\":\"$identifier\",\"title\":\"$title\",\"creator\":\"Author\",\"language\":\"eng\",\"year\":2001}"

    @Test
    fun podcastChipFiltersWithThePodcastMarker() {
        selectIaSource()
        searchFor("hobbit")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_book_1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // IA audio-type chips live in the Filter sheet in query mode.
        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SHEET)
        composeRule.onNodeWithTag("${SearchTags.AUDIO_TYPE_CHIP}.PODCASTS").performScrollTo().performClick()
        composeRule.onNodeWithTag(SearchTags.SHELF_DONE).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            capturedQueries.any { it.contains("subject:(podcast)") }
        }
    }

    @Test
    fun audiobooksChipMergesTaggedFirstThenUntaggedAudio() {
        // Tagged set: exactly 1 item. Rest: 2 items. Merged page 0 must render
        // [tagged, rest1, rest2] - tagged first, no duplicates (the tagged/rest
        // split is an exact set difference, verified live against IA).
        val countBody = """{"response":{"numFound":1,"start":0,"docs":[]}}"""
        val taggedBody = """{"response":{"numFound":1,"start":0,"docs":[${iaDoc("ia_tagged_1", "Tagged Audiobook")}]}}"""
        val restBody = """{"response":{"numFound":381,"start":0,"docs":[${iaDoc("ia_rest_1", "Rest One")},${iaDoc("ia_rest_2", "Rest Two")}]}}"""
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val q = request.requestUrl?.queryParameter("q").orEmpty()
                val rows = request.requestUrl?.queryParameter("rows").orEmpty()
                capturedQueries.add(q)
                val body = when {
                    q.contains("-collection:") -> restBody
                    q.contains("subject:(audiobooks") && rows == "1" -> countBody
                    q.contains("subject:(audiobooks") -> taggedBody
                    else -> iaSearchBody
                }
                return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
            }
        }
        selectIaSource()
        searchFor("hobbit")
        // Review item 1: ALL with a term now ranks tagged audiobooks first -
        // the initial page is [tagged, rest...] (no ia_book_1 upload rows).
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_tagged_1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SHEET)
        composeRule.onNodeWithTag("${SearchTags.AUDIO_TYPE_CHIP}.AUDIOBOOKS").performScrollTo().performClick()
        composeRule.onNodeWithTag(SearchTags.SHELF_DONE).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_tagged_1")
                .fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_rest_1")
                    .fetchSemanticsNodes().isNotEmpty()
        }
        // Order: the tagged item renders above the untagged ones.
        val taggedTop = composeRule
            .onNodeWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_tagged_1")
            .fetchSemanticsNode().boundsInRoot.top
        val restTop = composeRule
            .onNodeWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_rest_1")
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue("tagged audiobooks must render first", taggedTop < restTop)
        // No duplicates: the tagged item appears exactly once.
        assertEquals(
            1,
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.INTERNET_ARCHIVE.ia_tagged_1")
                .fetchSemanticsNodes().size,
        )
        // The merge issued the rest query (exclusion clauses).
        assertTrue(capturedQueries.any { it.contains("-collection:") })
    }
}
