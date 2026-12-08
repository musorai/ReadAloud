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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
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
 *   `200 {"success":true,"updated":true}`.
 * - The pre-upload "already on your server" lookup: mandatory, because a
 *   duplicate upload answers 200 and APPENDS files to the existing item
 *   (`upload_duplicate_title_author.json`) — there is no 409.
 */
class AbsClientChaptersLookupTest {
    private lateinit var server: MockWebServer
    private lateinit var client: AbsClient
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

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
    fun findItemByTitleAuthorReturnsTheMatchingItem() = runTest {
        server.enqueue(
            jsonResponse(
                """{"book":[
                     {"libraryItem":{"id":"li-wrong","media":{"metadata":{"title":"Clockwork Hour","authorName":"Someone Else"}}}},
                     {"libraryItem":{"id":"li-right","media":{"metadata":{"title":"Clockwork Hour","authorName":"Nora Marshal"}}}}
                   ],"narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}""",
            ),
        )
        val found = client.findItemByTitleAuthor("lib1", "Clockwork Hour", "Nora Marshal")
        assertEquals("li-right", found?.id)
        val path = server.takeRequest().path.orEmpty()
        assertTrue(
            "lookup must run over the library search endpoint, was: $path",
            path.startsWith("/api/libraries/lib1/search?"),
        )
    }

    @Test
    fun findItemByTitleAuthorMatchesCaseAndWhitespaceInsensitively() = runTest {
        server.enqueue(
            jsonResponse(
                """{"book":[{"libraryItem":{"id":"li1","media":{"metadata":{"title":"  Clockwork Hour ","authorName":" Nora Marshal "}}}}],
                   "narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}""",
            ),
        )
        val found = client.findItemByTitleAuthor("lib1", "clockwork hour", "nora marshal")
        assertEquals("li1", found?.id)
    }

    @Test
    fun findItemByTitleAuthorReturnsNullWhenAuthorDiffers() = runTest {
        server.enqueue(
            jsonResponse(
                """{"book":[{"libraryItem":{"id":"li1","media":{"metadata":{"title":"Clockwork Hour","authorName":"Someone Else"}}}}],
                   "narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}""",
            ),
        )
        assertNull(client.findItemByTitleAuthor("lib1", "Clockwork Hour", "Nora Marshal"))
    }

    @Test
    fun findItemByTitleAuthorReturnsNullOnNoHits() = runTest {
        server.enqueue(
            jsonResponse("""{"book":[],"narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}"""),
        )
        assertNull(client.findItemByTitleAuthor("lib1", "Missing Book", "Nobody"))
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
        assertEquals("li-ru", found?.id)
        val path = server.takeRequest().path.orEmpty()
        assertTrue(
            "the Cyrillic query must arrive URL-encoded, was: $path",
            path.contains("q=%D0%91%D0%B5%D0%BB%D0%B0%D1%8F"),
        )
    }
}
