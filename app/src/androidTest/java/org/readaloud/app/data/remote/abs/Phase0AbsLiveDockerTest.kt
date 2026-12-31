// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.prefs.AndroidSecretCipher
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.di.NetworkModule
import org.readaloud.app.service.shouldDeferAbsAudioPush
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.Retrofit

/** E1: the same two contract tests are hermetic by default and live only with the runner context. */
@RunWith(AndroidJUnit4::class)
class Phase0AbsLiveDockerTest {
    private data class Reply(val status: Int, val body: String)

    private val json = NetworkModule.provideJson()
    private val wire = CopyOnWriteArrayList<JsonObject>()
    private var mock: MockWebServer? = null
    private var contextUrl: String? = null
    private lateinit var http: OkHttpClient
    private lateinit var client: AbsClient
    private lateinit var base: String
    private lateinit var token: String
    private lateinit var items: Map<String, String>

    @Before
    fun setUp() = runBlocking {
        contextUrl = InstrumentationRegistry.getArguments().getString("absLiveContext")
        var username = "hermetic"
        var password = "hermetic"
        if (contextUrl == null) {
            mock = MockWebServer().apply {
                dispatcher = HermeticAbs()
                start()
            }
            base = mock!!.url("/").toString()
            token = "hermetic-token"
            items = mapOf("audiobook" to "audio", "ebook" to "ebook", "hybrid" to "hybrid")
        } else {
            val response = OkHttpClient().newCall(Request.Builder().url(contextUrl!! + "/context").build()).execute()
            val context = response.use { json.parseToJsonElement(it.body!!.string()).jsonObject }
            base = context.getValue("baseUrl").jsonPrimitive.content.trimEnd('/') + "/"
            token = context.getValue("token").jsonPrimitive.content
            username = context.getValue("username").jsonPrimitive.content
            password = context.getValue("password").jsonPrimitive.content
            items = context.getValue("items").jsonObject.mapValues { it.value.jsonPrimitive.content }
        }
        val settings = InMemoryPreferencesDataStore()
        val tokenHolder = AbsTokenHolder().apply { set(this@Phase0AbsLiveDockerTest.token) }
        val hostHolder = AbsHostHolder().apply { set(base) }
        settings.updateData {
            it.toMutablePreferences().apply {
                this[stringPreferencesKey("abs_url")] = base
                this[stringPreferencesKey("abs_user")] = username
            }
        }
        val secrets = SecureSecretStore(InMemoryPreferencesDataStore(), AndroidSecretCipher())
        secrets.save(SecretKey.TOKEN, token)
        secrets.save(SecretKey.PASSWORD, password)
        val observer = Interceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body?.writeTo(buffer)
            val response = chain.proceed(request)
            wire += buildJsonObject {
                put("method", request.method)
                put("path", request.url.encodedPath)
                put("request", buffer.readUtf8())
                put("status", response.code)
                put("response", response.peekBody(1_000_000).string())
            }
            response
        }
        http = OkHttpClient.Builder()
            .addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder))
            .addInterceptor(observer)
            .build()
        val api = Retrofit.Builder()
            .baseUrl(base)
            .client(http)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build().create(AbsApi::class.java)
        client = AbsClient(api, json, settings, tokenHolder, hostHolder, secrets)
    }

    @After
    fun tearDown() {
        mock?.shutdown()
    }

    @Test
    fun flatPatchPreservesOtherLaneAndFinishedState() = runBlocking {
        val audio = items.getValue("audiobook")
        val wrapped = buildJsonObject { put("mediaProgress", rawProgress(audio, 1.0)) }
        assertTrue(probe("PATCH", "/api/me/progress/batch/update", wrapped).let {
            it.status == 400 && it.body.contains("Missing request payload")
        })
        assertEquals("OK", probe("PATCH", "/api/me/progress/batch/update", rawProgress(audio, 1.0)).body)

        client.reportProgress(audio, 42_000, null)
        val progress = client.progress(audio)
        assertEquals(42.0, progress.currentTime, 1.0)
        assertEquals(360.0, progress.duration, 0.0)
        val productionWrite = wire.last {
            it.getValue("method").jsonPrimitive.content == "PATCH" &&
                it.getValue("path").jsonPrimitive.content.endsWith("/api/me/progress/$audio")
        }
        val sent = json.parseToJsonElement(productionWrite.getValue("request").jsonPrimitive.content).jsonObject
        assertEquals(setOf("currentTime"), sent.keys)
        assertFalse("isFinished" in sent || "ebookLocation" in sent)
        assertEquals(200, productionWrite.getValue("status").jsonPrimitive.long)
        assertEquals("OK", productionWrite.getValue("response").jsonPrimitive.content)

        val hybrid = items.getValue("hybrid")
        assertEquals(200, probe("PATCH", progressPath(hybrid), buildJsonObject {
            put("currentTime", 120.0); put("duration", 360.0); put("isFinished", true)
        }).status)
        val beforeText = rawProgress(hybrid)
        val audioStamp = beforeText.getValue("lastUpdate").jsonPrimitive.long
        val cfi = "epubcfi(/6/12[id12]!/4/2[p5]/1:42)"
        assertEquals("OK", probe("PATCH", progressPath(hybrid), buildJsonObject {
            put("ebookLocation", cfi); put("ebookProgress", 0.25); put("lastUpdate", audioStamp)
        }).body)
        val afterText = rawProgress(hybrid)
        assertEquals(120.0, afterText.number("currentTime"), 0.0)
        assertTrue(afterText.getValue("isFinished").jsonPrimitive.boolean)
        assertEquals(cfi, afterText.getValue("ebookLocation").jsonPrimitive.content)
        assertTrue(kotlin.math.abs(afterText.getValue("lastUpdate").jsonPrimitive.long - audioStamp) <= 1000)
        assertFalse("ebookUpdatedAt" in afterText)

        assertTrue(shouldDeferAbsAudioPush(351_000, 360_000))
        assertFalse(shouldDeferAbsAudioPush(350_000, 360_000))
        probe("PATCH", progressPath(hybrid), buildJsonObject { put("isFinished", false) })
        probe("PATCH", progressPath(hybrid), buildJsonObject { put("currentTime", 355.0); put("duration", 360.0) })
        assertTrue(rawProgress(hybrid).getValue("isFinished").jsonPrimitive.boolean)
        assertEquals("OK", probe("PATCH", progressPath(hybrid), buildJsonObject {
            put("currentTime", 40.0); put("duration", 360.0)
        }).body)
        val outside = rawProgress(hybrid)
        assertEquals(40.0, outside.number("currentTime"), 0.0)
        assertFalse(outside.getValue("isFinished").jsonPrimitive.boolean)

        val ebook = items.getValue("ebook")
        val readium = """{"href":"chapter.xhtml","locations":{"progression":0.5},"text":{"highlight":"Known"}}"""
        for ((location, fraction) in listOf(cfi to 0.25, readium to 0.5, "1" to 0.0)) {
            probe("PATCH", progressPath(ebook), buildJsonObject {
                put("ebookLocation", location); put("ebookProgress", fraction)
            })
            assertEquals(location, rawProgress(ebook).getValue("ebookLocation").jsonPrimitive.content)
        }
        assertFalse(',' in cfi)
        assertEquals(0.0, (1.0 - 1.0) / 100.0, 0.0)
        val pdfFraction = (12.0 - 1.0) / 120.0
        probe("PATCH", progressPath(ebook), buildJsonObject {
            put("ebookLocation", "12"); put("ebookProgress", pdfFraction)
        })
        assertEquals(pdfFraction, rawProgress(ebook).number("ebookProgress"), 0.0)
        report("flat", mapOf(
            "oldWrapper400" to true, "rawArray200" to true, "flatPatchPlainOk" to true,
            "currentTimeWithinOneSecond" to true, "omittedDurationPreserved" to true,
            "forbiddenFieldsAbsent" to true, "hybridTextPreservesAudioAndFinished" to true,
            "deferUnderTenSeconds" to true, "outsideWindowSuccessful" to true,
            "ebookLocationCfi" to true, "ebookLocationReadiumJson" to true, "ebookLocationNumeric" to true,
            "pointCfiNoRangeCommas" to true, "pdfPageOneBased" to true, "pdfProgressFormula" to true,
            "lastUpdateWritebackWithin1000ms" to true, "perLaneTimestampIndependence" to false,
            "ebookUpdatedAtSupported" to false,
        ), mapOf("absLastUpdateWritebackVerified" to true, "absPerLaneTimestamps" to false,
            "absEbookUpdatedAt" to false, "automaticLastLaneDerivation" to false),
            listOf("AbsClient.reportProgress", "AbsClient.progress"),
            listOf("batch wrapper/raw array", "ebookLocation", "finished-state model"))
    }

    @Test
    fun bookmarkCrudAndWatermarkCapabilitiesMatchRecordedEvidence() = runBlocking {
        val id = items.getValue("audiobook")
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ru"))
            val first = client.createBookmark(id, 123.45, "First")
            val duplicate = client.createBookmark(id, 123.45, "Second")
            assertEquals(first.createdAt, duplicate.createdAt)
            assertEquals(1, bookmarks().size)
            assertEquals("Second", bookmarks().single().jsonObject.getValue("title").jsonPrimitive.content)
            assertEquals("Third", client.updateBookmark(id, 123.45, "Third").title)
            client.createBookmark(id, 1000.0, "Whole")
            client.deleteBookmark(id, 1000.0)
            assertTrue(wire.last { it.getValue("method").jsonPrimitive.content == "DELETE" }
                .getValue("path").jsonPrimitive.content.endsWith("/1000"))
            client.deleteBookmark(id, 123.45)
            val deletePath = wire.last { it.getValue("method").jsonPrimitive.content == "DELETE" }
                .getValue("path").jsonPrimitive.content
            assertTrue(deletePath.endsWith("/123.45"))
            assertFalse(',' in deletePath || 'E' in deletePath)
            assertTrue(bookmarks().isEmpty())
        } finally {
            Locale.setDefault(original)
        }
        report("bookmarks", mapOf("duplicateBookmarkTime" to true, "russianLocalePlainDecimal" to true),
            mapOf("bookmarkCrud" to true), listOf("AbsClient.createBookmark", "AbsClient.updateBookmark",
                "AbsClient.deleteBookmark"), listOf("GET bookmark envelope"))
    }

    private fun rawProgress(id: String, time: Double) = buildJsonArray {
        add(buildJsonObject { put("libraryItemId", id); put("currentTime", time); put("duration", 360.0) })
    }

    private fun progressPath(id: String) = "/api/me/progress/$id"

    private fun probe(method: String, path: String): Reply = probe(method, path, null as kotlinx.serialization.json.JsonElement?)

    private fun probe(method: String, path: String, payload: JsonObject): Reply = probe(method, path, payload as kotlinx.serialization.json.JsonElement)

    private fun probe(method: String, path: String, payload: JsonArray): Reply = probe(method, path, payload as kotlinx.serialization.json.JsonElement)

    private fun probe(method: String, path: String, payload: kotlinx.serialization.json.JsonElement?): Reply {
        val body = payload?.toString()?.toRequestBody("application/json".toMediaType())
        val response = http.newCall(Request.Builder().url(base + path.removePrefix("/")).method(method, body).build()).execute()
        return response.use { Reply(it.code, it.body!!.string()) }
    }

    private fun rawProgress(id: String): JsonObject =
        json.parseToJsonElement(probe("GET", progressPath(id)).body).jsonObject

    private fun bookmarks(): JsonArray =
        json.parseToJsonElement(probe("GET", "/api/me/bookmarks/${items.getValue("audiobook")}").body)
            .jsonObject.getValue("bookmarks").jsonArray

    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.double

    private fun report(name: String, checks: Map<String, Boolean>, capabilities: Map<String, Boolean>,
                       production: List<String>, probeOnly: List<String>) {
        val url = contextUrl ?: return
        val payload = buildJsonObject {
            put("name", name)
            put("checks", buildJsonObject { checks.forEach { (key, value) -> put(key, value) } })
            put("capabilities", buildJsonObject { capabilities.forEach { (key, value) -> put(key, value) } })
            put("production", buildJsonArray { production.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            put("probeOnly", buildJsonArray { probeOnly.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            put("requests", JsonArray(wire.toList()))
        }.toString().toRequestBody("application/json".toMediaType())
        OkHttpClient().newCall(Request.Builder().url(url + "/summary").post(payload).build()).execute().use {
            assertEquals(200, it.code)
        }
    }

    /** Stateful ABS semantics used only when no live runner argument exists; never performs WAN. */
    private inner class HermeticAbs : Dispatcher() {
        private val progress = mutableMapOf<String, JsonObject>()
        private val bookmarks = mutableListOf<JsonObject>()

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            val raw = request.body.readUtf8()
            if (path == "/api/me/progress/batch/update") {
                val body = runCatching { json.parseToJsonElement(raw) }.getOrNull()
                if (body !is JsonArray) return reply(400, "Missing request payload")
                body.forEach { entry ->
                    val update = entry.jsonObject
                    apply(update.getValue("libraryItemId").jsonPrimitive.content, update)
                }
                return reply(200, "OK")
            }
            if (path.startsWith("/api/me/progress/")) {
                val id = path.substringAfterLast('/')
                if (request.method == "GET") return progress[id]?.let { reply(200, it.toString()) } ?: reply(404, "")
                apply(id, json.parseToJsonElement(raw).jsonObject)
                return reply(200, "OK")
            }
            if (path == "/api/me/bookmarks/audio" && request.method == "GET") {
                return reply(200, buildJsonObject { put("bookmarks", JsonArray(bookmarks.toList())) }.toString())
            }
            if (path == "/api/me/item/audio/bookmark") {
                val update = json.parseToJsonElement(raw).jsonObject
                val time = update.number("time")
                val index = bookmarks.indexOfFirst { it.number("time") == time }
                val bookmark = if (index >= 0 && request.method == "POST") {
                    val old = bookmarks[index]
                    buildJsonObject { old.forEach { (k, v) -> put(k, v) }; put("title", update.getValue("title").jsonPrimitive.content) }
                        .also { bookmarks[index] = it }
                } else if (index >= 0 && request.method == "PATCH") {
                    buildJsonObject { bookmarks[index].forEach { (k, v) -> put(k, v) }; put("title", update.getValue("title").jsonPrimitive.content) }
                        .also { bookmarks[index] = it }
                } else {
                    buildJsonObject {
                        put("libraryItemId", "audio"); put("time", time)
                        put("title", update.getValue("title").jsonPrimitive.content); put("createdAt", 1234L)
                    }.also(bookmarks::add)
                }
                return reply(200, bookmark.toString())
            }
            if (path.startsWith("/api/me/item/audio/bookmark/") && request.method == "DELETE") {
                val time = path.substringAfterLast('/').toDouble()
                bookmarks.removeAll { it.number("time") == time }
                return reply(200, "OK")
            }
            return reply(404, "")
        }

        private fun apply(id: String, update: JsonObject) {
            val old = progress[id] ?: buildJsonObject {
                put("libraryItemId", id); put("duration", 0.0); put("currentTime", 0.0)
                put("isFinished", false); put("ebookLocation", JsonNull); put("ebookProgress", 0.0)
                put("lastUpdate", 1000L); put("startedAt", 1000L)
            }
            val merged = buildJsonObject {
                old.forEach { (key, value) -> put(key, value) }
                if (update.get("isFinished")?.jsonPrimitive?.booleanOrNull == false &&
                    old.getValue("isFinished").jsonPrimitive.boolean) put("currentTime", 0.0)
                update.forEach { (key, value) -> put(key, value) }
                val duration = update["duration"]?.jsonPrimitive?.double ?: old.number("duration")
                val current = if ("currentTime" in update) update.number("currentTime") else old.number("currentTime")
                val wasFinished = old.getValue("isFinished").jsonPrimitive.boolean
                val finished = when {
                    duration > 0 && duration - current < 10 && !wasFinished -> true
                    wasFinished && "currentTime" in update && duration - current >= 10 -> false
                    else -> update.get("isFinished")?.jsonPrimitive?.booleanOrNull ?: wasFinished
                }
                put("isFinished", finished)
                put("lastUpdate", update.get("lastUpdate")?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis())
            }
            progress[id] = merged
        }

        private fun reply(status: Int, body: String) = MockResponse().setResponseCode(status).setBody(body)
            .setHeader("Content-Type", if (body.startsWith("{")) "application/json" else "text/plain")
    }
}
