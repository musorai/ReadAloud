// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.data.repository.KnigavuheEntityHandler
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.entity.EntityTags
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * E2E: Knigavuhe in the unified catalogue (provider design 2/6, K2). The
 * fake graph carries the source like any other: enablement isolation, the
 * federated result list, card-derived entity refs through the REAL handler
 * (MockWebServer + recorded fixtures), and the genre lane's slug token.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class KnigavuheDiscoveryE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // Home starts reading the feed and charts when the activity is created.
    @get:Rule(order = 1)
    val reset = org.readaloud.app.testing.FakeHolderResetRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    private lateinit var server: MockWebServer

    private val kvBook = Book(
        id = "kv1",
        source = BookSource.KNIGAVUHE,
        title = "Книга в Ухе Тест",
        author = "Тест Тестов",
        language = "ru",
    )

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        // Synthetic pages (the recorded fixtures live in src/test/fixtures,
        // which is not device-readable; the scraper itself is fixture-tested
        // in the unit suite). The markup mirrors the verified card structure.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val body = when {
                    path.startsWith("/search/") -> SYNTHETIC_SEARCH_PAGE
                    path.startsWith("/author/") || path.startsWith("/reader/") ||
                        path.startsWith("/genre/") || path.startsWith("/series/") ->
                        SYNTHETIC_LISTING_PAGE
                    else -> SYNTHETIC_BOOK_PAGE
                }
                return MockResponse()
                    .setBody(body)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
            }
        }
    }

    @After
    fun tearDown() = server.shutdown()

    private fun goToDiscover() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
    }

    private fun search(text: String) {
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput(text)
    }

    @Test
    fun enabledSourceFeedsDiscover() {
        // Design 6 row 1: enabling adds eligible results to the unified list.
        FakeHolder.settingsRepository.state.value = org.readaloud.app.domain.model.AppSettings(
            enabledSources = listOf("KNIGAVUHE"),
        )
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.KNIGAVUHE to listOf(kvBook),
        )
        goToDiscover()
        search("Книга")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.KNIGAVUHE.kv1")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun disablingExcludesNewResults() {
        // Design 6 row 1: disabling excludes NEW discovery results (personal
        // data retention is covered by the existing suites).
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.KNIGAVUHE to listOf(kvBook),
        )
        FakeHolder.settingsRepository.state.value = org.readaloud.app.domain.model.AppSettings(
            enabledSources = listOf("KNIGAVUHE"),
        )
        goToDiscover()
        search("Книга")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.KNIGAVUHE.kv1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        FakeHolder.settingsRepository.state.value = org.readaloud.app.domain.model.AppSettings(
            enabledSources = listOf("LIBRIVOX"),
        )
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.KNIGAVUHE.kv1")
                .fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun entityChipsComeFromKnigavuheCards() {
        // Review finding 22: refs are derived from the search cards through
        // the REAL handler (fixtures), with slug identities.
        val base = server.url("/").toString().trimEnd('/')
        FakeHolder.entitySearchRepository.knigavuheHandler =
            org.readaloud.app.testing.KnigavuheTestStack.handler(
                json = Json { ignoreUnknownKeys = true },
                baseUrl = base,
            )
        FakeHolder.settingsRepository.state.value = org.readaloud.app.domain.model.AppSettings(
            enabledSources = listOf("KNIGAVUHE"),
        )
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.KNIGAVUHE to listOf(kvBook),
        )
        goToDiscover()
        search("Тест")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag(
                "${SearchTags.ENTITY_CHIP}.AUTHOR.KNIGAVUHE.test-author",
            ).fetchSemanticsNodes().isNotEmpty()
        }
        // The chip opens the author page, which lists the site's books.
        composeRule.onNodeWithTag(
            "${SearchTags.ENTITY_CHIP}.AUTHOR.KNIGAVUHE.test-author",
        ).performClick()
        composeRule.awaitTag(EntityTags.TITLE)
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${EntityTags.BOOK_ROW}.KNIGAVUHE.kv-test")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun genreLaneRoutesTheSlugToken() {
        // Finding 13: the lane chip carries the SLUG token (tag) and shows the
        // site's label; the click routes the federated genre search to
        // Knigavuhe alone.
        FakeHolder.settingsRepository.state.value = org.readaloud.app.domain.model.AppSettings(
            enabledSources = listOf("KNIGAVUHE"),
        )
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.KNIGAVUHE to listOf(kvBook),
        )
        // Home lane: wait for the Knigavuhe chip. The TAG carries the slug
        // token; the chip SHOWS the site's label (finding 13: one token form
        // for routing, native labels for display).
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${HomeTags.GENRE_CHIP}.fantastika")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Фантастика и фэнтези").assertExists()
        composeRule.onNodeWithTag("${HomeTags.GENRE_CHIP}.fantastika").performClick()
        // Discover opens with the genre selected and queries Knigavuhe.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.GENRE_CHIP}.fantastika")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 8000) {
            FakeHolder.bookRepository.searchQueries.any {
                it.source == BookSource.KNIGAVUHE && it.genre == "fantastika"
            }
        }
    }

    // --- Synthetic pages mirroring the verified card structure ---

    private companion object {
        val SYNTHETIC_SEARCH_PAGE = """
            <html><body><div id="books_list">
            <div class="bookitem">
              <a class="bookitem_cover" href="/book/kv-test/">
                <img class="bookitem_cover_img" src="https://s5.knigavuhe.org/1/covers/1/1.jpg" alt="Тест">
              </a>
              <div class="bookitem_right">
                <div class="bookitem_name"><a href="/book/kv-test/" class="bookitem_name">Тестовая книга</a></div>
                <span class="bookitem_author"><span class="bookitem_author_label">автор</span>
                  <a href="/author/test-author/">Тест Автор</a></span>
                <div class="bookitem_genre"><a href="/genre/fantastika/">Фантастика и фэнтези</a></div>
                <div class="bookitem_meta">
                  <div class="bookitem_meta_block"><span class="bookitem_icon -reader"></span>
                    <span class="bookitem_meta_label">Читает</span>
                    <span class="single_reader"><a class="with_icon" href="/reader/test-reader/">Тест Чтец</a></span>
                  </div>
                  <div class="bookitem_meta_block"><span class="bookitem_icon -serie"></span>
                    <span class="bookitem_meta_label">Цикл «<a href="/series/test-series/">Тестовый цикл</a>»</span>
                  </div>
                  <span class="bookitem_icon -views"></span>
                </div>
              </div>
            </div>
            </div></body></html>
        """.trimIndent()

        val SYNTHETIC_LISTING_PAGE = """
            <html><body><div id="books_list">
            <div class="bookitem">
              <a class="bookitem_cover" href="/book/kv-test/">
                <img class="bookitem_cover_img" src="https://s5.knigavuhe.org/1/covers/1/1.jpg" alt="Тест">
              </a>
              <div class="bookitem_right">
                <div class="bookitem_name"><a href="/book/kv-test/" class="bookitem_name">Тестовая книга</a></div>
                <span class="bookitem_author"><span class="bookitem_author_label">автор</span>
                  <a href="/author/test-author/">Тест Автор</a></span>
                <span class="bookitem_icon -views"></span>
              </div>
            </div>
            </div></body></html>
        """.trimIndent()

        val SYNTHETIC_BOOK_PAGE = """
            <html><head>
            <meta property="og:title" content="Тест Автор - Тестовая книга">
            <meta property="og:image" content="https://s5.knigavuhe.org/1/covers/1/1.jpg">
            </head><body>
            <span class="book_title_elem"><span class="book_title_elem book_title_name">Тестовая книга</span></span>
            <div class="book_genre_pretitle"><a href="/genre/fantastika/">Фантастика и фэнтези</a></div>
            <div class="book_serie_block_title">Цикл «<a href="/series/test-series/">Тестовый цикл</a>»</div>
            <script>new BookPlayer(99, [
              {"id":101,"title":"Тест 01","url":"https://s5.knigavuhe.org/1/audio/99/abcdef0123456789/kv-test-01.mp3","error":0,"duration":3600,"duration_float":3600.0}
            ]);</script>
            </body></html>
        """.trimIndent()
    }
}
