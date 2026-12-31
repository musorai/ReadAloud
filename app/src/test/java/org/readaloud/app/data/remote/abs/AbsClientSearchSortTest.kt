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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.Retrofit

/**
 * Regression tests for the two v0.0.13 Audiobookshelf defect fixes (DESIGN.md
 * "Confirmed defects"):
 *
 * 1. The /search endpoint returns an entity-grouped envelope
 *    {book:[{libraryItem}], narrators, genres, series, authors, tags} with no
 *    `results` key. Parsing it as AbsItemsResponse yielded zero books. The client
 *    must parse AbsSearchResponse and unwrap book[].libraryItem.
 * 2. The items endpoint reads `desc` ('1'/'0'), not `sortDesc`. Sending sortDesc is
 *    silently ignored, leaving the sort ascending. The client must send `desc`.
 *
 * Both envelopes are the real shapes recorded from ABS v2.38.0 on 2026-12-06.
 */
class AbsClientSearchSortTest {
    private lateinit var server: MockWebServer
    private lateinit var dataStore: InMemoryPreferencesDataStore
    private lateinit var tokenHolder: AbsTokenHolder
    private lateinit var hostHolder: AbsHostHolder
    private lateinit var secretStore: SecureSecretStore
    private lateinit var client: AbsClient
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        dataStore = InMemoryPreferencesDataStore()
        tokenHolder = AbsTokenHolder()
        hostHolder = AbsHostHolder()
        secretStore = SecureSecretStore(dataStore, JvmSecretCipher())
        val ok = OkHttpClient.Builder().addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder)).build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(ok)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        client = AbsClient(api, json, dataStore, tokenHolder, hostHolder, secretStore)
        // Seed a session so withAuthRetry resolves the base URL and the interceptor
        // can attach a bearer; the enqueued responses succeed, so no re-login occurs.
        tokenHolder.set("tok")
        hostHolder.set(server.url("/").toString())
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

    @Test
    fun itemsSendsDescParamNotSortDesc() = runTest {
        server.enqueue(jsonResponse("""{"results":[],"total":0,"limit":20,"page":0}"""))
        client.items("lib1", page = 0, limit = 20, sort = "addedAt", sortDesc = true)
        val path = server.takeRequest().path ?: ""
        assertTrue("expected desc=1 in: $path", path.contains("desc=1"))
        assertFalse("must not send the ignored sortDesc param: $path", path.contains("sortDesc"))
    }

    @Test
    fun itemsSendsDescZeroForAscending() = runTest {
        server.enqueue(jsonResponse("""{"results":[],"total":0,"limit":20,"page":0}"""))
        client.items("lib1", page = 0, limit = 20, sort = "media.metadata.title", sortDesc = false)
        val path = server.takeRequest().path ?: ""
        assertTrue("expected desc=0 in: $path", path.contains("desc=0"))
        assertFalse("must not send the ignored sortDesc param: $path", path.contains("sortDesc"))
    }

    @Test
    fun itemDetailRequestsExpandedSoTracksArePresent() = runTest {
        // C6: without `?expanded=1` ABS 2.38 omits media.tracks entirely and
        // every ABS book collapsed to one chapter at file/0 (playback broke).
        server.enqueue(jsonResponse("""{"id":"li1","media":{"metadata":{"title":"T"}}}"""))
        client.item("li1")
        val path = server.takeRequest().path ?: ""
        assertTrue("item detail must request ?expanded=1, was: $path", path.contains("/api/items/li1?expanded=1"))
    }

    @Test
    fun searchParsesEntityGroupedEnvelope() = runTest {
        // Real shape recorded from ABS v2.38.0: book hits wrap a libraryItem, and
        // the entity groups are present but empty here. No `results` key exists.
        server.enqueue(
            jsonResponse(
                """{"book":[{"libraryItem":{"id":"li1","libraryId":"lib1","addedAt":1700000000,""" +
                    """"media":{"metadata":{"title":"TestBook","authorName":"TestAuthor"},""" +
                    """"tracks":[{"ino":1,"index":0}]}}}],"narrators":[],"tags":[],"genres":[],"series":[],"authors":[]}""",
            ),
        )
        val response = client.search("lib1", "Test")
        assertEquals(1, response.book.size)
        val item = response.book.first().libraryItem
        assertEquals("li1", item.id)
        assertEquals("TestBook", item.media?.metadata?.title)
        assertEquals("TestAuthor", item.media?.metadata?.authorName)
    }

    @Test
    fun searchResponseParsesRecordedFixtureWithoutResultsKey() {
        // Pure parse: the old code path read `.results`, which is absent, returning
        // zero books. The new DTO reads `book[].libraryItem`.
        val payload =
            """{"book":[{"libraryItem":{"id":"li1","media":{"metadata":{"title":"Die Verwandlung","authorName":"Franz Kafka"}}}}],""" +
                """"narrators":[{"name":"Markus Wachenheim","numBooks":3}],"genres":[],"series":[],"authors":[],"tags":[]}"""
        val parsed = json.decodeFromString(AbsSearchResponse.serializer(), payload)
        assertEquals(1, parsed.book.size)
        assertEquals("Die Verwandlung", parsed.book.first().libraryItem.media?.metadata?.title)
        // The entity groups are ignored by this DTO until entity search needs them;
        // ignoreUnknownKeys must not choke on them.
    }

    @Test
    fun searchResponseWithEmptyBookParsesToEmptyList() {
        val parsed = json.decodeFromString(AbsSearchResponse.serializer(), """{"book":[]}""")
        assertTrue(parsed.book.isEmpty())
    }

    private fun jsonResponse(body: String) =
        MockResponse().setBody(body).setHeader("Content-Type", "application/json")
}