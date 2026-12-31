// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import androidx.datastore.preferences.core.stringPreferencesKey
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.remote.abs.AbsApi
import org.readaloud.app.data.remote.abs.AbsAuthInterceptor
import org.readaloud.app.data.remote.abs.AbsClient
import org.readaloud.app.data.remote.abs.AbsHostHolder
import org.readaloud.app.data.remote.abs.AbsTokenHolder
import org.readaloud.app.di.NetworkModule
import retrofit2.Retrofit

/**
 * Shared MockWebServer harness for ABS client tests (register row
 * "AbsHarnessTest"): the REAL client stack — [AbsApi] over Retrofit with the
 * auth interceptor, holders and the production Json config ([NetworkModule]) —
 * pointed at a MockWebServer that serves the RECORDED fixtures from
 * `app/src/test/fixtures/abs/` (ABS v2.38.0). Every ABS client test used to
 * copy-paste this wiring; new tests build on [AbsMockHarness] instead of a
 * FakeAbsServer class.
 *
 * The harness seeds a stored session, so `withAuthRetry` resolves the base
 * URL and the interceptor attaches the bearer token without a re-login.
 */
class AbsMockHarness : AutoCloseable {

    val server: MockWebServer = MockWebServer()
    val json: Json = NetworkModule.provideJson()
    val client: AbsClient

    private val dataStore = InMemoryPreferencesDataStore()

    init {
        server.start()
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
        runBlocking {
            dataStore.updateData { prefs ->
                prefs.toMutablePreferences().apply {
                    this[stringPreferencesKey("abs_url")] = server.url("/").toString()
                }
            }
        }
    }

    /** Enqueues a raw JSON response body. */
    fun enqueueJson(body: String, code: Int = 200) {
        server.enqueue(
            MockResponse().setResponseCode(code).setBody(body).setHeader("Content-Type", "application/json"),
        )
    }

    /**
     * Enqueues a RECORDED fixture from `app/src/test/fixtures/abs/` (e.g.
     * "search_entity_groups.json", "personalized_shelves.json").
     */
    fun enqueueFixture(name: String) {
        enqueueJson(File("src/test/fixtures/abs/$name").readText())
    }

    /** The recorded request path of the call the client just made. */
    fun takePath(): String = server.takeRequest().path.orEmpty()

    /** Blocks (bounded) until the next request arrives; returns its JSON body. */
    fun takeRequestBody(): String =
        server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS)
            ?.body?.readUtf8().orEmpty()

    /** Shuts the MockWebServer down (the harness is [AutoCloseable]). */
    override fun close() {
        server.shutdown()
    }
}
