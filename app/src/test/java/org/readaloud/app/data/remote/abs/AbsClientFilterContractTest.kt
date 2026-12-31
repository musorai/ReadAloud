// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.stringPreferencesKey
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.util.Base64
import java.net.URLEncoder
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import org.readaloud.app.di.NetworkModule
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.Retrofit

/**
 * F3.5 (H7) CONTRACT TESTS against the LIVE fixtures recorded from
 * Audiobookshelf 2.38.0 (`app/src/test/fixtures/abs/live/`, README section a):
 *
 * - a RAW filter value returns `total: 0` in every group (the raw fixtures
 *   record it), and a raw Cyrillic value CRASHES the server process;
 * - the base64-then-URL-encoded value returns the recorded books.
 *
 * Each case enqueues the fixture's recorded b64 response and asserts the
 * client sends exactly the recorded encoded query — and never the raw value.
 */
class AbsClientFilterContractTest {
    private lateinit var server: MockWebServer
    private lateinit var dataStore: InMemoryPreferencesDataStore
    private lateinit var tokenHolder: AbsTokenHolder
    private lateinit var hostHolder: AbsHostHolder
    private lateinit var client: AbsClient

    /** The production Json config (NetworkModule), not a test-only one. */
    private val json: Json = NetworkModule.provideJson()

    /** raw filter (what the caller passes) -> live fixture with the recorded exchange. */
    private val cases = listOf(
        Case(
            name = "authors, ASCII id (2 books)",
            fixture = "filter_authors_18a5a2fc-0feb-40ed-bd51-edd74d66d00b_b64.json",
            rawFilter = "authors.18a5a2fc-0feb-40ed-bd51-edd74d66d00b",
        ),
        Case(
            name = "authors, Cyrillic author id",
            fixture = "filter_authors_e5c98f37-23c9-42cc-b7b4-6a26390e6e5d_b64.json",
            rawFilter = "authors.e5c98f37-23c9-42cc-b7b4-6a26390e6e5d",
        ),
        Case(
            name = "series id (2 books)",
            fixture = "filter_series_325ed8f9-7313-4a13-9632-a13662ed1bd1_b64.json",
            rawFilter = "series.325ed8f9-7313-4a13-9632-a13662ed1bd1",
        ),
        Case(
            name = "narrator, ASCII name",
            fixture = "filter_narrators_marcus_reed_b64.json",
            rawFilter = "narrators.Marcus Reed",
        ),
        Case(
            name = "narrator, Cyrillic name",
            fixture = "filter_narrators_cyrillic_b64.json",
            rawFilter = "narrators.Пётр Ильич Смирнов",
        ),
        Case(
            name = "genre, ASCII name",
            fixture = "filter_genres_steampunk_b64.json",
            rawFilter = "genres.Steampunk",
        ),
        Case(
            name = "genre, Cyrillic name",
            fixture = "filter_genres_cyrillic_b64.json",
            rawFilter = "genres.Классика",
        ),
    )

    private data class Case(val name: String, val fixture: String, val rawFilter: String)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        dataStore = InMemoryPreferencesDataStore()
        tokenHolder = AbsTokenHolder()
        hostHolder = AbsHostHolder()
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
        client = AbsClient(api, json, dataStore, tokenHolder, hostHolder, SecureSecretStore(dataStore, JvmSecretCipher()))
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
    fun authorsAsciiIdSendsRecordedBase64Query() = runContract(cases[0])

    @Test
    fun authorsCyrillicIdSendsRecordedBase64Query() = runContract(cases[1])

    @Test
    fun seriesIdSendsRecordedBase64Query() = runContract(cases[2])

    @Test
    fun narratorAsciiNameSendsRecordedBase64Query() = runContract(cases[3])

    @Test
    fun narratorCyrillicNameSendsRecordedBase64Query() = runContract(cases[4])

    @Test
    fun genreAsciiNameSendsRecordedBase64Query() = runContract(cases[5])

    @Test
    fun genreCyrillicNameSendsRecordedBase64Query() = runContract(cases[6])

    /** Every raw fixture records `total: 0` — the reason F3.5 exists at all. */
    @Test
    fun rawFixturesRecordZeroResultsForEveryGroup() {
        listOf(
            "filter_authors_18a5a2fc-0feb-40ed-bd51-edd74d66d00b_raw.json",
            "filter_authors_e5c98f37-23c9-42cc-b7b4-6a26390e6e5d_raw.json",
            "filter_series_325ed8f9-7313-4a13-9632-a13662ed1bd1_raw.json",
            "filter_narrators_marcus_reed_raw.json",
            "filter_narrators_cyrillic_raw.json",
            "filter_genres_steampunk_raw.json",
        ).forEach { name ->
            val fixture = json.parseToJsonElement(File("src/test/fixtures/abs/live/$name").readText()).jsonObject
            val raw = fixture["raw"]?.jsonObject ?: fixture
            assertEquals("$name must record a zero-result raw probe", 0, raw["total"]!!.jsonPrimitive.int)
        }
    }

    private fun runContract(case: Case) = runTest {
        val fixture = json.parseToJsonElement(
            File("src/test/fixtures/abs/live/${case.fixture}").readText(),
        ).jsonObject
        val recorded = recordedExchange(fixture)
        // Fixture sanity: the recorded query equals base64+URL-encode of the raw value.
        val expectedQuery = "filter=" + case.rawFilter.encodedLocally()
        assertEquals("${case.name}: recorded query vs local encoding", expectedQuery, recorded.encodedQuery)
        assertTrue(
            "${case.name}: the raw value must never travel the wire",
            !recorded.encodedQuery.contains(case.rawFilter.substringAfter('.')),
        )

        server.enqueue(
            MockResponse()
                .setBody(recorded.response.toString())
                .setHeader("Content-Type", "application/json"),
        )
        client.items("lib1", page = 0, limit = 100, sort = "addedAt", sortDesc = false, filter = case.rawFilter)

        val path = server.takeRequest().path.orEmpty()
        assertTrue(
            "${case.name}: request must carry the recorded encoded filter, was: $path",
            path.contains(expectedQuery),
        )
        assertFalse(
            "${case.name}: raw value must not appear in the request, was: $path",
            path.contains(case.rawFilter.substringAfter('.')),
        )
        // The parsed response must yield the recorded books.
        val parsed = json.decodeFromString(AbsItemsResponse.serializer(), recorded.response.toString())
        assertEquals("${case.name}: total", recorded.total, parsed.total)
        assertEquals(
            "${case.name}: titles",
            recorded.titles,
            parsed.results.map { it.media?.metadata?.title },
        )
    }

    private class RecordedExchange(
        val encodedQuery: String,
        val response: JsonObject,
        val total: Int,
        val titles: List<String>,
    )

    /**
     * The live fixtures use two shapes: most wrap the b64 probe under `b64`
     * (with the recorded `query`), the Cyrillic genre one is flat with the
     * response at the top level.
     */
    private fun recordedExchange(fixture: JsonObject): RecordedExchange {
        val b64 = fixture["b64"]?.jsonObject
        return if (b64 != null) {
            RecordedExchange(
                encodedQuery = fixture["query"]!!.jsonPrimitive.content,
                response = b64["response"]!!.jsonObject,
                total = b64["total"]!!.jsonPrimitive.int,
                titles = b64["titles"]!!.jsonArray.map { it.jsonPrimitive.content },
            )
        } else {
            val filter = fixture["filter"]!!.jsonPrimitive.content
            val base64 = filter.substringAfter('.')
            RecordedExchange(
                encodedQuery = "filter=${filter.substringBefore('.')}." +
                    URLEncoder.encode(base64, "UTF-8"),
                response = fixture["response"]!!.jsonObject,
                total = fixture["total"]!!.jsonPrimitive.int,
                titles = fixture["titles"]!!.jsonArray.map { it.jsonPrimitive.content },
            )
        }
    }

    /** The exact encoding F3.5 prescribes: base64 (UTF-8), then URL-encode. */
    private fun String.encodedLocally(): String {
        val group = substringBefore('.')
        val value = substringAfter('.')
        val base64 = Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
        return "$group.${URLEncoder.encode(base64, "UTF-8")}"
    }
}
