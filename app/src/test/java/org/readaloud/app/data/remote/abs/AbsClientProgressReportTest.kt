// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.stringPreferencesKey
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.Retrofit

/**
 * PR-0A: proves the ABS progress push speaks the REAL single-item contract
 * (`PATCH /api/me/progress/<id>` with a flat JSON body answering plain `"OK"`),
 * against a MockWebServer [Dispatcher] that enforces ABS `batchUpdateMediaProgress`
 * / `MeController` rules — never a blind `200` mock.
 */
class AbsClientProgressReportTest {
    private lateinit var server: MockWebServer
    private lateinit var dataStore: InMemoryPreferencesDataStore
    private lateinit var tokenHolder: AbsTokenHolder
    private lateinit var hostHolder: AbsHostHolder
    private lateinit var secretStore: SecureSecretStore
    private lateinit var json: Json
    private lateinit var api: AbsApi
    private lateinit var client: AbsClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        dataStore = InMemoryPreferencesDataStore()
        tokenHolder = AbsTokenHolder()
        hostHolder = AbsHostHolder()
        secretStore = SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher())
        json = Json { ignoreUnknownKeys = true }
        val ok = OkHttpClient.Builder().addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder)).build()
        api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(ok)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        client = AbsClient(api, json, dataStore, tokenHolder, hostHolder, secretStore)
    }

    @After
    fun tearDown() = server.shutdown()

    private suspend fun seedSession(baseUrl: String = server.url("/").toString()) {
        tokenHolder.set("tok")
        hostHolder.set(baseUrl)
        dataStore.updateData {
            it.toMutablePreferences().apply {
                this[stringPreferencesKey("abs_url")] = baseUrl
                this[stringPreferencesKey("abs_user")] = "user"
            }
        }
        secretStore.save(SecretKey.TOKEN, "tok")
        secretStore.save(SecretKey.PASSWORD, "pass")
    }

    /**
     * Simulates the real ABS endpoints involved in a progress push:
     * - legacy batch endpoint OR a `mediaProgress`-wrapped body -> `400 'Missing request payload'`;
     * - `PATCH /.../api/me/progress/<id>` with flat `currentTime` number and no forbidden keys -> `200` plain `"OK"`;
     * - everything else -> `404`/`405`.
     */
    private fun strictAbsDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            if (request.method == "PATCH" && path.endsWith("/api/me/progress/batch/update")) {
                return MockResponse().setResponseCode(400).setBody("Missing request payload")
            }
            if (request.method == "PATCH" && path.matches(Regex(".*\\/api\\/me\\/progress\\/[^/]+"))) {
                val raw = request.body.snapshot().utf8()
                val element = runCatching { Json.parseToJsonElement(raw) }.getOrNull()
                if (element !is JsonObject) {
                    return MockResponse().setResponseCode(400).setBody("Missing request payload")
                }
                if ("mediaProgress" in element) {
                    return MockResponse().setResponseCode(400).setBody("Missing request payload")
                }
                val currentTime = element["currentTime"]?.let { it as? kotlinx.serialization.json.JsonPrimitive }
                if (currentTime == null || currentTime.isString || "isFinished" in element) {
                    return MockResponse().setResponseCode(400).setBody("Invalid progress payload")
                }
                return MockResponse().setResponseCode(200).setBody("OK").setHeader("Content-Type", "text/plain")
            }
            if (request.method == "PATCH" && path.contains("/progress")) {
                return MockResponse().setResponseCode(400).setBody("Missing request payload")
            }
            return MockResponse().setResponseCode(404)
        }
    }

    @Test
    fun strictServerAcceptsSingleItemFlatBodyAndRejectsLegacyBatchWrapperAndPath() = runTest {
        seedSession()
        server.dispatcher = strictAbsDispatcher()

        // Valid known-duration shape succeeds against plain-text "OK".
        client.reportProgress("item1", 4_000L, 24_000L)
        // Valid unknown-duration shape succeeds too.
        client.reportProgress("item1", 4_000L, null)

        val first = server.takeRequest()
        assertEquals("PATCH", first.method)
        assertEquals("/api/me/progress/item1", first.path)
        assertEquals(setOf("currentTime", "duration"), first.body.readUtf8().let { json.parseToJsonElement(it).jsonObject }.keys)

        val second = server.takeRequest()
        assertEquals("PATCH", second.method)
        assertEquals("/api/me/progress/item1", second.path)
        assertEquals(setOf("currentTime"), json.parseToJsonElement(second.body.readUtf8()).jsonObject.keys)

        // Red/green proof the mock really enforces ABS's rules (NOT blind 200):
        // 1) The OLD endpoint + OLD batch wrapper is rejected with 400.
        val legacyBatchBody = """{"mediaProgress":[{"libraryItemId":"item1","currentTime":4.0,"duration":24.0}]}"""
            .toRequestBody("application/json".toMediaType())
        val oldEndpointResponse = api.updateMediaProgress(
            server.url("/api/me/progress/batch/update").toString(),
            legacyBatchBody,
        )
        assertEquals(400, oldEndpointResponse.code())
        assertEquals("Missing request payload", oldEndpointResponse.errorBody()?.string())
        oldEndpointResponse.errorBody()?.close()

        // 2) Even on the RIGHT path, a `mediaProgress`-wrapped body is rejected 400.
        val wrappedOnRightPath = api.updateMediaProgress(
            server.url("/api/me/progress/item1").toString(),
            legacyBatchBody,
        )
        assertEquals(400, wrappedOnRightPath.code())
        wrappedOnRightPath.errorBody()?.close()
        assertEquals(4, server.requestCount)
    }

    @Test
    fun legacyShapedPushThroughClientFailsAgainstStrictServer() = runTest {
        seedSession()
        server.dispatcher = strictAbsDispatcher()

        // Calling the API with the pre-fix batch endpoint + wrapper surfaces
        // the non-2xx exactly like AbsClient surfaces failed writes.
        val response = api.updateMediaProgress(
            server.url("/api/me/progress/batch/update").toString(),
            """{"mediaProgress":[{"libraryItemId":"item1","currentTime":1.0}]}"""
                .toRequestBody("application/json".toMediaType()),
        )
        assertFalse(response.isSuccessful)
        response.errorBody()?.close()
        assertTrue(server.takeRequest().path!!.endsWith("/api/me/progress/batch/update"))
    }

    @Test
    fun reportProgressBodyShapeMatrixAndBasePathPrefix() = runTest {
        val prefixedBase = server.url("/abs/").toString()
        seedSession(prefixedBase)
        server.enqueue(MockResponse().setBody("OK").setHeader("Content-Type", "text/plain"))
        client.reportProgress("item1", 4_000L, 24_000L)
        var req = server.takeRequest()
        assertEquals("PATCH", req.method)
        assertEquals("/abs/api/me/progress/item1", req.path)
        var obj = json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals(setOf("currentTime", "duration"), obj.keys)
        assertEquals(4.0, obj.getValue("currentTime").jsonPrimitive.double, 1e-9)
        assertEquals(24.0, obj.getValue("duration").jsonPrimitive.double, 1e-9)

        for (unknownDuration in listOf(null, 0L, -100L)) {
            server.enqueue(MockResponse().setBody("OK").setHeader("Content-Type", "text/plain"))
            client.reportProgress("item1", 4_000L, unknownDuration)
            req = server.takeRequest()
            assertEquals("PATCH", req.method)
            assertEquals("/abs/api/me/progress/item1", req.path)
            obj = json.parseToJsonElement(req.body.readUtf8()).jsonObject
            assertEquals("durationMs=$unknownDuration must omit duration", setOf("currentTime"), obj.keys)
            assertEquals(4.0, obj.getValue("currentTime").jsonPrimitive.double, 1e-9)
            assertFalse(obj.getValue("currentTime").jsonPrimitive.isString)
        }
    }

    @Test
    fun non2xxOnSingleItemEndpointThrowsAbsUnreachableException() = runTest {
        seedSession()
        server.enqueue(MockResponse().setResponseCode(400).setBody("Missing request payload"))
        try {
            client.reportProgress("item1", 4_000L, 0L)
            fail("expected AbsUnreachableException on 400")
        } catch (e: AbsUnreachableException) {
            // expected
        }
        val req = server.takeRequest()
        assertEquals("/api/me/progress/item1", req.path)
        assertEquals(setOf("currentTime"), json.parseToJsonElement(req.body.readUtf8()).jsonObject.keys)
    }
}
