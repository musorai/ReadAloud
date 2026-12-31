// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.stringPreferencesKey
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.di.NetworkModule
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.Retrofit

/**
 * F4.8 prerequisites on [AbsClient] (the copy worker itself is out of scope
 * here), verified against the live ABS 2.38.0 fixtures
 * (`app/src/test/fixtures/abs/live/`):
 *
 * - D3: `POST /api/items/:id/chapters` needs the OBJECT body
 *   `{"chapters":[{index,start,end,title}]}` (a raw array answers 400;
 *   `chapters_array_body.json` vs `chapters_object_body.json`) and answers
 *   `200 {"success":true,"updated":true}`. A2: the server rejects the WHOLE
 *   batch when any title is blank, so the client substitutes "Chapter N".
 * - The pre-upload "already on your server" lookup: mandatory, because a
 *   duplicate upload answers 200 and APPENDS files to the existing item
 *   (`upload_duplicate_title_author.json`) — there is no 409. A1: the server
 *   search caps at 12 without an explicit limit, so the lookup sends
 *   `&limit=100`, retries once wider when the window is full, and reports
 *   INCONCLUSIVE (refuse to upload) when even the wider window is full.
 */
class AbsClientChaptersLookupTest {
    private lateinit var server: MockWebServer
    private lateinit var client: AbsClient
    private val json: Json = NetworkModule.provideJson()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val dataStore = InMemoryPreferencesDataStore()
        val tokenHolder = AbsTokenHolder()
        val hostHolder = AbsHostHolder()
        tokenHolder.set("tok")
        hostHolder.set(server.url("/").toString())
        val ok = OkHttpClient.Builder()
            .addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder))
            .build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(ok)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        client = AbsClient(
            api, json, dataStore, tokenHolder, hostHolder,
            SecureSecretStore(dataStore, JvmSecretCipher()),
        )
        kotlinx.coroutines.runBlocking {
            dataStore.updateData {
                it.toMutablePreferences().apply {
                    this[stringPreferencesKey("abs_url")] = server.url("/").toString()
                }
            }
        }
    }

    @After
    fun tearDown() = server.shutdown()

    private fun jsonResponse(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setBody(body).setHeader("Content-Type", "application/json")

    /** A search-envelope body with `count` distinct book hits. */
    private fun searchBody(count: Int, match: Pair<String, String>? = null): String {
        val hits = (1..count).map { i ->
            val (title, author) = match?.takeIf { i == count } ?: ("Filler Book $i" to "Filler Author $i")
            """{"libraryItem":{"id":"li$i","media":{"metadata":{"title":"$title","authorName":"$author"}}}}"""
        }
        return """{"book":[${hits.joinToString(",")}],"narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}"""
    }

    // ---------------------------- D3 ----------------------------

    @Test
    fun postChaptersSendsObjectBodyWithSecondsAndParsesSuccess() = runTest {
        // Recorded success body from chapters_object_body.json.
        server.enqueue(jsonResponse("""{"success": true, "updated": true}"""))
        val response = client.postChapters(
            "item1",
            listOf(
                AbsChapterUpload(index = 0, start = 0.0, end = 4.0, title = "Ch 1"),
                AbsChapterUpload(index = 1, start = 4.0, end = 15.0, title = "Ch 2"),
            ),
        )
        assertTrue(response.isSuccessful)
        assertEquals(
            AbsChaptersResult(success = true, updated = true),
            json.decodeFromString(AbsChaptersResult.serializer(), response.body()?.string().orEmpty()),
        )
        val recorded = server.takeRequest()
        assertEquals("/api/items/item1/chapters", recorded.path)
        assertEquals("POST", recorded.method)
        val body = recorded.body.readUtf8()
        assertTrue(
            "body must be the object envelope, was: $body",
            body.contains("\"chapters\":["),
        )
        assertTrue(body.contains("\"index\":0"))
        assertTrue(body.contains("\"start\":0.0"))
        assertTrue(body.contains("\"end\":4.0"))
        assertTrue(body.contains("\"title\":\"Ch 1\""))
    }

    @Test
    fun postChaptersSurfacesTheErrorStatusForWorkerMapping() = runTest {
        // A raw-array-style rejection: 400 "Bad Request" must stay inspectable.
        server.enqueue(jsonResponse("\"Bad Request\"", code = 400))
        val response = client.postChapters("item1", listOf(AbsChapterUpload(0, 0.0, 1.0, "x")))
        assertEquals(400, response.code())
        response.errorBody()?.close()
    }

    @Test
    fun postChaptersReplacesBlankTitlesSoTheBatchIsNotRejected() = runTest {
        // A2: a null/empty title rejects the WHOLE batch with 400.
        server.enqueue(jsonResponse("""{"success": true, "updated": true}"""))
        client.postChapters(
            "item1",
            listOf(
                AbsChapterUpload(index = 0, start = 0.0, end = 4.0, title = ""),
                AbsChapterUpload(index = 1, start = 4.0, end = 8.0, title = "   "),
            ),
        )
        val body = server.takeRequest().body.readUtf8()
        assertTrue("blank titles must fall back to Chapter N, was: $body", body.contains("\"title\":\"Chapter 1\""))
        assertTrue(body.contains("\"title\":\"Chapter 2\""))
    }

    // ------------------------ the lookup ------------------------

    @Test
    fun findItemByTitleAuthorReturnsTheMatchAndSendsAnExplicitLimit() = runTest {
        server.enqueue(jsonResponse(searchBody(2, "Clockwork Hour" to "Nora Marshal")))
        val found = client.findItemByTitleAuthor("lib1", "Clockwork Hour", "Nora Marshal")
        assertEquals(AbsTitleAuthorLookup.Found::class, found::class)
        assertEquals("li2", (found as AbsTitleAuthorLookup.Found).item.id)
        val path = server.takeRequest().path.orEmpty()
        assertTrue(
            "lookup must run over the library search endpoint, was: $path",
            path.startsWith("/api/libraries/lib1/search?"),
        )
        // A1: without an explicit limit ABS 2.38 caps the hits at 12.
        assertTrue("must send an explicit limit, was: $path", path.contains("limit=100"))
    }

    @Test
    fun findItemByTitleAuthorMatchesCaseAndWhitespaceInsensitively() = runTest {
        server.enqueue(
            jsonResponse(
                """{"book":[{"libraryItem":{"id":"li1","media":{"metadata":{"title":"  Clockwork Hour ","authorName":" Nora Marshal "}}}}],
                   "narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}""",
            ),
        )
        val found = client.findItemByTitleAuthor("lib1", "clockwork   hour", "nora marshal")
        assertEquals(AbsTitleAuthorLookup.Found::class, found::class)
    }

    @Test
    fun findItemByTitleAuthorMatchesOneAuthorOfAMultiAuthorBook() = runTest {
        // A3: authorName is the comma-joined display form; the per-author
        // list is what a single author must be matched against.
        server.enqueue(
            jsonResponse(
                """{"book":[{"libraryItem":{"id":"li-multi","media":{"metadata":{
                     "title":"Joint Book",
                     "authorName":"Author One, Author Two",
                     "authors":[{"id":"a1","name":"Author One"},{"id":"a2","name":"Author Two"}]
                   }}}}],
                   "narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}""",
            ),
        )
        val found = client.findItemByTitleAuthor("lib1", "Joint Book", "Author Two")
        assertEquals("li-multi", (found as AbsTitleAuthorLookup.Found).item.id)
    }

    @Test
    fun findItemByTitleAuthorNormalizesUnicodeFormAndCollapsesWhitespace() = runTest {
        // A3: the same name in NFD vs NFC must still match (ё as е + U+0308).
        val nfdAuthor = "Пе\u0308тр Ильич Смирнов"
        server.enqueue(
            jsonResponse(
                """{"book":[{"libraryItem":{"id":"li-nfd","media":{"metadata":{
                     "title":"Белая стая","authorName":"Пётр Ильич Смирнов"
                   }}}}],
                   "narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}""",
            ),
        )
        val found = client.findItemByTitleAuthor("lib1", "Белая стая", nfdAuthor)
        assertEquals("li-nfd", (found as AbsTitleAuthorLookup.Found).item.id)
    }

    @Test
    fun findItemByTitleAuthorReportsNotFoundWhenTheWindowDecides() = runTest {
        server.enqueue(jsonResponse(searchBody(13))) // 13+ hits, no match inside
        val found = client.findItemByTitleAuthor("lib1", "Missing Book", "Nobody")
        assertEquals(AbsTitleAuthorLookup.NotFound, found)
        server.takeRequest()
    }

    @Test
    fun findItemByTitleAuthorRetriesWiderWhenTheWindowIsFull() = runTest {
        // A1: 100 hits = full first window -> one wider retry; the wider
        // window decides.
        server.enqueue(jsonResponse(searchBody(100)))
        server.enqueue(jsonResponse(searchBody(150, "Late Book" to "Late Author")))
        val found = client.findItemByTitleAuthor("lib1", "Late Book", "Late Author")
        assertEquals("li150", (found as AbsTitleAuthorLookup.Found).item.id)
        val firstPath = server.takeRequest().path.orEmpty()
        assertTrue(
            "first window must carry limit=100, was: $firstPath",
            firstPath.endsWith("limit=100"),
        )
        val widerPath = server.takeRequest().path.orEmpty()
        assertTrue(
            "the retry must widen the window, was: $widerPath",
            widerPath.contains("limit=1000"),
        )    }

    @Test
    fun findItemByTitleAuthorIsInconclusiveWhenEvenTheWideWindowIsFull() = runTest {
        // A1: both windows full -> the distinct result the worker maps to
        // "refuse to upload" (a duplicate upload silently appends files).
        server.enqueue(jsonResponse(searchBody(100)))
        server.enqueue(jsonResponse(searchBody(1000)))
        val found = client.findItemByTitleAuthor("lib1", "Anywhere Book", "Anyone")
        assertEquals(AbsTitleAuthorLookup.Inconclusive, found)
    }

    @Test
    fun findItemByTitleAuthorUrlEncodesCyrillicQueries() = runTest {
        server.enqueue(
            jsonResponse(
                """{"book":[{"libraryItem":{"id":"li-ru","media":{"metadata":{"title":"Белая стая","authorName":"Анна Ахматова"}}}}],
                   "narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}""",
            ),
        )
        val found = client.findItemByTitleAuthor("lib1", "Белая стая", "Анна Ахматова")
        assertEquals("li-ru", (found as AbsTitleAuthorLookup.Found).item.id)
        val path = server.takeRequest().path.orEmpty()
        assertTrue(
            "the Cyrillic query must arrive URL-encoded, was: $path",
            path.contains("q=%D0%91%D0%B5%D0%BB%D0%B0%D1%8F"),
        )
    }
}
