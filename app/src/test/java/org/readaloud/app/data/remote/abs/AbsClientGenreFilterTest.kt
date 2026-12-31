// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.stringPreferencesKey
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.Retrofit

/** ABS genre browse filter: repository argument builder + wire encoding. */
class AbsClientGenreFilterTest {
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
    fun absGenreFilterBuildsGenresGroupAndRejectsBlankValues() {
        assertNull(absGenreFilter(null))
        assertNull(absGenreFilter(""))
        assertNull(absGenreFilter("   "))
        assertEquals("genres.Фантастика", absGenreFilter("Фантастика"))
        assertEquals("genres.Science Fiction & Fantasy", absGenreFilter("  Science Fiction & Fantasy "))
    }

    @Test
    fun itemsWithCyrillicGenreFilterSendsBase64UrlEncodedValueWithEscapedPadding() = runTest {
        server.enqueue(jsonResponse("""{"results":[],"total":0,"limit":20,"page":0}"""))
        client.items(
            "lib1", page = 0, limit = 20, sort = "addedAt", sortDesc = true,
            filter = absGenreFilter("Фантастика"),
        )

        val request = server.takeRequest()
        val path = request.path.orEmpty()
        assertTrue("expected library items endpoint, was: $path", path.startsWith("/api/libraries/lib1/items"))
        val base64 = Base64.getEncoder().encodeToString("Фантастика".toByteArray(Charsets.UTF_8))
        assertEquals("0KTQsNC90YLQsNGB0YLQuNC60LA=", base64)
        // '=' padding MUST travel as %3D in the raw query string.
        assertTrue(
            "expected URL-encoded base64 filter with %3D padding in $path",
            path.contains("filter=genres.0KTQsNC90YLQsNGB0YLQuNC60LA%3D") ||
                request.requestUrl?.encodedQuery.orEmpty().contains("filter=genres.0KTQsNC90YLQsNGB0YLQuNC60LA%3D"),
        )
        assertEquals("genres.$base64", request.requestUrl?.queryParameter("filter"))
        // No raw Cyrillic anywhere in the request target.
        assertTrue("no raw Cyrillic in $path", path.none { it.code > 127 })
        assertFalse(path.contains("Фантастика"))
    }

    @Test
    fun nonNullGenreFilterChangesRequestPathComparedToUnfilteredBrowse() = runTest {
        server.enqueue(jsonResponse("""{"results":[],"total":0,"limit":20,"page":0}"""))
        server.enqueue(jsonResponse("""{"results":[],"total":0,"limit":20,"page":0}"""))

        client.items("lib1", page = 0, limit = 20, sort = "addedAt", sortDesc = true)
        client.items(
            "lib1", page = 0, limit = 20, sort = "addedAt", sortDesc = true,
            filter = absGenreFilter("Classics"),
        )

        val unfiltered = server.takeRequest().path.orEmpty()
        val filtered = server.takeRequest().path.orEmpty()
        assertFalse("unfiltered browse must carry no filter param: $unfiltered", unfiltered.contains("filter="))
        assertNotEquals(unfiltered, filtered)
        assertTrue(filtered.startsWith("/api/libraries/lib1/items"))
        assertTrue(filtered.contains("filter=genres."))
    }

    private fun jsonResponse(body: String) =
        MockResponse().setBody(body).setHeader("Content-Type", "application/json")
}
