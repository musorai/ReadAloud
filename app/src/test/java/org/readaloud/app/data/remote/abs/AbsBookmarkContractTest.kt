// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.stringPreferencesKey
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.Response
import retrofit2.Retrofit

/** Phase 0 transport only: no bookmark table, UI, or text-edition calls. */
class AbsBookmarkContractTest {
    private lateinit var server: MockWebServer
    private lateinit var dataStore: InMemoryPreferencesDataStore
    private lateinit var tokenHolder: AbsTokenHolder
    private lateinit var hostHolder: AbsHostHolder
    private lateinit var secretStore: SecureSecretStore
    private lateinit var api: AbsApi
    private lateinit var client: AbsClient
    private val json = Json { ignoreUnknownKeys = true }
    private val responseBodiesClosed = AtomicInteger()

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        dataStore = InMemoryPreferencesDataStore()
        tokenHolder = AbsTokenHolder()
        hostHolder = AbsHostHolder()
        secretStore = SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher())
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder))
            .eventListenerFactory {
                object : EventListener() {
                    override fun responseBodyEnd(call: Call, byteCount: Long) {
                        responseBodiesClosed.incrementAndGet()
                    }
                }
            }
            .build()
        api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(okHttp)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        client = AbsClient(api, json, dataStore, tokenHolder, hostHolder, secretStore)
    }

    @After
    fun tearDown() = server.shutdown()

    private suspend fun seedSession() {
        val base = server.url("/").toString()
        tokenHolder.set("old")
        hostHolder.set(base)
        dataStore.updateData {
            it.toMutablePreferences().apply {
                this[stringPreferencesKey("abs_url")] = base
                this[stringPreferencesKey("abs_user")] = "user"
            }
        }
        secretStore.save(SecretKey.TOKEN, "old")
        secretStore.save(SecretKey.PASSWORD, "pass")
    }

    private fun jsonResponse(body: String, code: Int = 200) = MockResponse()
        .setResponseCode(code)
        .setBody(body)
        .setHeader("Content-Type", "application/json")

    private fun RecordedRequest.jsonBody(): JsonObject =
        json.parseToJsonElement(body.readUtf8()).jsonObject

    @Test
    fun crudUsesTimeIdentityAndMoveDeletesThenPosts() = runTest {
        seedSession()
        server.enqueue(jsonResponse("""[{"libraryItemId":"item1","time":123.45,"title":"Old"}]"""))
        assertEquals(123.45, client.bookmarks("item1").single().time, 0.0)
        assertEquals("GET", server.takeRequest().let { request ->
            assertEquals("/api/me/bookmarks/item1", request.path)
            request.method
        })

        server.enqueue(jsonResponse("""{"libraryItemId":"item1","time":123.45,"title":"Chapter 1"}"""))
        client.createBookmark("item1", 123.45, "Chapter 1")
        server.takeRequest().let { request ->
            assertEquals("POST", request.method)
            assertEquals("/api/me/item/item1/bookmark", request.path)
            val payload = request.jsonBody()
            assertEquals(setOf("time", "title"), payload.keys)
            assertEquals(123.45, payload.getValue("time").jsonPrimitive.double, 0.0)
        }

        server.enqueue(jsonResponse("""{"libraryItemId":"item1","time":123.45,"title":"Renamed"}"""))
        client.updateBookmark("item1", 123.45, "Renamed")
        server.takeRequest().let { request ->
            assertEquals("PATCH", request.method)
            assertEquals("/api/me/item/item1/bookmark", request.path)
            val payload = request.jsonBody()
            assertEquals(123.45, payload.getValue("time").jsonPrimitive.double, 0.0)
            assertEquals("Renamed", payload.getValue("title").jsonPrimitive.content)
        }

        server.enqueue(MockResponse().setBody("OK"))
        client.deleteBookmark("item1", 123.45)
        server.takeRequest().let { request ->
            assertEquals("DELETE", request.method)
            assertEquals("/api/me/item/item1/bookmark/123.45", request.path)
        }

        server.enqueue(MockResponse().setBody("OK"))
        server.enqueue(jsonResponse("""{"libraryItemId":"item1","time":200.0,"title":"Moved"}"""))
        client.moveBookmark("item1", 123.45, 200.0, "Moved")
        assertEquals("DELETE", server.takeRequest().let { request ->
            assertEquals("/api/me/item/item1/bookmark/123.45", request.path)
            request.method
        })
        server.takeRequest().let { request ->
            assertEquals("POST", request.method)
            assertEquals("/api/me/item/item1/bookmark", request.path)
            assertEquals(200.0, request.jsonBody().getValue("time").jsonPrimitive.double, 0.0)
        }
    }

    @Test
    fun russianLocalePathsStayPlainDecimal() = runTest {
        seedSession()
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale("ru"))
            val expected = mapOf(123.45 to "123.45", 1000.0 to "1000", 123.456789 to "123.456789")
            expected.forEach { (time, pathTime) ->
                server.enqueue(MockResponse().setBody("OK"))
                client.deleteBookmark("item1", time)
                val request = server.takeRequest()
                assertEquals("/api/me/item/item1/bookmark/$pathTime", request.path)
                assertTrue(request.path.orEmpty().none { it == ',' || it == 'E' })
            }
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun invalidTimeTitleAndAuthRetryCloseBodies() = runTest {
        seedSession()
        var rejectedFirstValidWrite = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/login") {
                    return jsonResponse("""{"user":{"token":"new"}}""")
                }
                val raw = request.body.snapshot().utf8()
                if (Regex("\"time\"\\s*:\\s*(null|NaN|-?Infinity)").containsMatchIn(raw)) {
                    return MockResponse().setResponseCode(400).setBody("Invalid time")
                }
                val payload = json.parseToJsonElement(raw).jsonObject
                if (payload["time"] is JsonNull) {
                    return MockResponse().setResponseCode(400).setBody("Invalid time")
                }
                val title = payload["title"]?.jsonPrimitive?.contentOrNull
                if (title.isNullOrBlank()) {
                    return MockResponse().setResponseCode(400).setBody("Invalid title")
                }
                if (!rejectedFirstValidWrite) {
                    rejectedFirstValidWrite = true
                    return MockResponse().setResponseCode(401).setBody("expired")
                }
                return jsonResponse("""{"libraryItemId":"item1","time":1.0,"title":"$title"}""")
            }
        }

        val invalidPayloads = listOf(
            """{"time":null,"title":"Bad"}""" to "Invalid time",
            """{"time":NaN,"title":"Bad"}""" to "Invalid time",
            """{"time":Infinity,"title":"Bad"}""" to "Invalid time",
            """{"time":1.0,"title":"   "}""" to "Invalid title",
        )
        invalidPayloads.forEach { (payload, message) ->
            val response = rawPost(payload)
            assertEquals(400, response.code())
            assertEquals(message, response.errorBody()?.string())
            response.errorBody()?.close()
        }
        repeat(invalidPayloads.size) { server.takeRequest() }

        val created = client.createBookmark("item1", 1.0, "Valid")
        assertEquals("Valid", created.title)
        assertEquals("old", server.takeRequest().getHeader("Authorization")?.removePrefix("Bearer "))
        assertEquals("/login", server.takeRequest().path)
        val retry = server.takeRequest()
        assertEquals("new", retry.getHeader("Authorization")?.removePrefix("Bearer "))
        assertEquals(invalidPayloads.size + 3, server.requestCount)
        assertEquals(server.requestCount, responseBodiesClosed.get())
    }

    private suspend fun rawPost(payload: String): Response<ResponseBody> = api.createBookmark(
        server.url("/api/me/item/item1/bookmark").toString(),
        payload.toRequestBody("application/json".toMediaType()),
    )
}
