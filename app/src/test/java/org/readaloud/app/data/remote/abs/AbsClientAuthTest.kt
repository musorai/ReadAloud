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
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.Retrofit

class AbsClientAuthTest {
    private lateinit var server: MockWebServer
    private lateinit var dataStore: InMemoryPreferencesDataStore
    private lateinit var tokenHolder: AbsTokenHolder
    private lateinit var hostHolder: AbsHostHolder
    private lateinit var secretStore: SecureSecretStore
    private lateinit var client: AbsClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        dataStore = InMemoryPreferencesDataStore()
        tokenHolder = AbsTokenHolder()
        hostHolder = AbsHostHolder()
        secretStore = SecureSecretStore(dataStore, JvmSecretCipher())
        val json = Json { ignoreUnknownKeys = true }
        val ok = OkHttpClient.Builder().addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder)).build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(ok)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        client = AbsClient(api, json, dataStore, tokenHolder, secretStore)
    }

    @After
    fun tearDown() = server.shutdown()

    private suspend fun seedStoredSession(token: String = "old") {
        tokenHolder.set(token)
        hostHolder.set(server.url("/").toString())
        dataStore.updateData {
            it.toMutablePreferences().apply {
                this[stringPreferencesKey("abs_url")] = server.url("/").toString()
                this[stringPreferencesKey("abs_user")] = "user"
                this[stringPreferencesKey("abs_token")] = token
            }
        }
        secretStore.saveSecret("pass")
    }

    @Test
    fun loginStoresTokenUrlAndEncryptedPassword() = runTest {
        server.enqueue(
            MockResponse()
                .setBody("""{"user":{"token":"tok123"}}""")
                .setHeader("Content-Type", "application/json"),
        )
        val token = client.login(server.url("/").toString(), "user", "pass")
        assertEquals("tok123", token)
        assertEquals("tok123", tokenHolder.token.value)
        assertEquals("pass", secretStore.readSecret())
        val recorded = server.takeRequest()
        assertEquals("/login", recorded.path)
        assertNull(recorded.getHeader("Authorization"))
    }

    @Test
    fun unauthorizedTriggersOneSilentReLoginThenSucceeds() = runTest {
        seedStoredSession()
        // Stored token is rejected; the client re-logs-in once and retries.
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse()
                .setBody("""{"user":{"token":"tok2"}}""")
                .setHeader("Content-Type", "application/json"),
        )
        server.enqueue(
            MockResponse()
                .setBody("""{"libraries":[{"id":"lib1","name":"Main","folders":[{"id":"fol1","fullPath":"/audiobooks"}]}]}""")
                .setHeader("Content-Type", "application/json"),
        )
        val result = client.libraries()
        assertEquals("lib1", result.libraries.first().id)
        assertEquals(3, server.requestCount)
        assertEquals("tok2", tokenHolder.token.value)
    }

    @Test
    fun repeatedUnauthorizedSurfacesAuthException() = runTest {
        seedStoredSession()
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client.libraries()
            throw AssertionError("expected AbsAuthException")
        } catch (e: AbsAuthException) {
            // expected: the silent re-login itself was rejected
        }
    }

    @Test
    fun interceptorAttachesBearerForAbsHost() = runTest {
        tokenHolder.set("tok")
        hostHolder.set(server.url("/").toString())
        server.enqueue(MockResponse().setBody("{}"))
        val ok = OkHttpClient.Builder().addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder)).build()
        ok.newCall(okhttp3.Request.Builder().url(server.url("/api/anything")).build())
            .execute().use { it.body?.string() }
        assertEquals("Bearer tok", server.takeRequest().getHeader("Authorization"))
    }
}