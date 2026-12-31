// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.stringPreferencesKey
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecretRead
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.HttpException
import retrofit2.Retrofit

class AbsClientAuthTest {
    private lateinit var server: MockWebServer
    private lateinit var dataStore: InMemoryPreferencesDataStore
    private lateinit var secretsStore: InMemoryPreferencesDataStore
    private lateinit var tokenHolder: AbsTokenHolder
    private lateinit var hostHolder: AbsHostHolder
    private lateinit var secretStore: SecureSecretStore
    private lateinit var client: AbsClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        // TWO stores like production: settings (client) vs secrets.
        dataStore = InMemoryPreferencesDataStore()
        secretsStore = InMemoryPreferencesDataStore()
        tokenHolder = AbsTokenHolder()
        hostHolder = AbsHostHolder()
        secretStore = SecureSecretStore(secretsStore, JvmSecretCipher())
        val json = Json { ignoreUnknownKeys = true }
        val ok = OkHttpClient.Builder().addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder)).build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(ok)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        client = AbsClient(api, json, dataStore, tokenHolder, hostHolder, secretStore)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun jsonResponse(body: String): MockResponse =
        MockResponse().setBody(body).setHeader("Content-Type", "application/json")

    private suspend fun seedStoredSession(token: String = "old") {
        tokenHolder.set(token)
        hostHolder.set(server.url("/").toString())
        dataStore.updateData {
            it.toMutablePreferences().apply {
                this[stringPreferencesKey("abs_url")] = server.url("/").toString()
                this[stringPreferencesKey("abs_user")] = "user"
            }
        }
        secretStore.save(SecretKey.TOKEN, token)
        secretStore.save(SecretKey.PASSWORD, "pass")
    }

    /**
     * NIT (re-check): `AbsClient.login` was removed — nothing in production
     * called it (the connect flow is authenticate + commitSession, the silent
     * path is reloginOnce). The commit contract it covered lives here: the
     * commit stores URL, user, token (encrypted) and password together.
     */
    @Test
    fun commitSessionStoresTokenUrlAndEncryptedPassword() = runTest {
        server.enqueue(jsonResponse("""{"user":{"token":"tok123"}}"""))
        val base = client.normalize(server.url("/").toString())
        val token = client.authenticate(base, "user", "pass")
        client.commitSession(base, "user", token, "pass")
        assertEquals("tok123", tokenHolder.token.value)
        // F3.9: the JWT lives in the Keystore-backed store, never in plain DataStore.
        assertEquals("tok123", (secretStore.read(SecretKey.TOKEN) as SecretRead.Value).text)
        assertEquals("pass", (secretStore.read(SecretKey.PASSWORD) as SecretRead.Value).text)
        val recorded = server.takeRequest()
        assertEquals("/login", recorded.path)
        assertNull(recorded.getHeader("Authorization"))
    }

    @Test
    fun unauthorizedTriggersOneSilentReLoginThenSucceeds() = runTest {
        seedStoredSession()
        // Stored token is rejected; the client re-logs-in once and retries.
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(jsonResponse("""{"user":{"token":"tok2"}}"""))
        server.enqueue(
            jsonResponse(
                """{"libraries":[{"id":"lib1","name":"Main","folders":[{"id":"fol1","fullPath":"/audiobooks"}]}]}""",
            ),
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
            fail("expected AbsAuthException")
        } catch (e: AbsAuthException) {
            // expected: the silent re-login itself was rejected
        }
    }

    /**
     * Re-check MINOR-4 (security): a commit that fails on the SECOND secret
     * save (token already saved, password fails) must restore BOTH previous
     * blobs on the SECRETS store. The first version of the rollback (a)
     * deleted the token, destroying the still-working session, and (b) read
     * and wrote its snapshots on the SETTINGS DataStore, so the new token
     * survived under the rolled-back URL — one server's token could be sent
     * to another server on the next cold start.
     */
    @Test
    fun failedPasswordSaveRestoresBothSecretBlobsOnTheSecretsStore() = runTest {
        // A working session is committed first (the cipher still works).
        server.enqueue(jsonResponse("""{"user":{"token":"tok1"}}"""))
        val base = client.normalize(server.url("/").toString())
        val tok1 = client.authenticate(base, "user", "pass1")
        client.commitSession(base, "user", tok1, "pass1")
        assertEquals(SecretRead.Value("tok1"), secretStore.read(SecretKey.TOKEN))

        // A counting cipher: commit 2 saves the TOKEN (encrypt #3) and fails
        // on the PASSWORD save (encrypt #4).
        val countingCipher = object : org.readaloud.app.data.local.prefs.SecretCipher {
            private val delegate = org.readaloud.app.data.local.prefs.JvmSecretCipher()
            private var encrypts = 0
            var failFromEncrypt = Int.MAX_VALUE
            override fun encrypt(plain: ByteArray): ByteArray {
                encrypts += 1
                if (encrypts >= failFromEncrypt) throw java.security.GeneralSecurityException("keystore gone")
                return delegate.encrypt(plain)
            }

            override fun decrypt(blob: ByteArray): ByteArray = delegate.decrypt(blob)
        }
        val brokenStore = org.readaloud.app.data.local.prefs.SecureSecretStore(secretsStore, countingCipher)
        val brokenJson = Json { ignoreUnknownKeys = true }
        val brokenApi = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder)).build())
            .addConverterFactory(brokenJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val brokenClient = AbsClient(brokenApi, brokenJson, dataStore, tokenHolder, hostHolder, brokenStore)
        countingCipher.failFromEncrypt = 2 // commit 2: encrypt 1 = token ok, encrypt 2 = password fails
        try {
            brokenClient.commitSession(base, "user", "tok2", "pass2")
            fail("expected the commit to fail")
        } catch (e: java.security.GeneralSecurityException) {
            // expected
        }

        // BOTH secrets are back to their previous blobs — the half-committed
        // tok2 blob did not survive (it was rolled back through the store).
        assertEquals(SecretRead.Value("tok1"), secretStore.read(SecretKey.TOKEN))
        assertEquals(SecretRead.Value("pass1"), secretStore.read(SecretKey.PASSWORD))
        // The URL/user roll back too; the holders stay on the working session.
        assertEquals(base, dataStore.data.firstOrNull()?.get(stringPreferencesKey("abs_url")))
        assertEquals("user", dataStore.data.firstOrNull()?.get(stringPreferencesKey("abs_user")))
        assertEquals("tok1", tokenHolder.token.value)
        // The tokens store (settings DataStore) never received secret blobs.
        assertNull(dataStore.data.firstOrNull()?.get(stringPreferencesKey("abs_token")))
    }

    /**
     * Review M2, second arm: when RESTORING the previous token blob itself
     * fails (transient storage error), the NEW token must not stay under the
     * rolled-back URL — it is deleted, forcing a re-auth on the next cold
     * start. And the password snapshot restores on the retrying store.
     */
    @Test
    fun failedTokenRestoreDeletesTheTokenInsteadOfLeavingTheNewOne() = runTest {
        server.enqueue(jsonResponse("""{"user":{"token":"tok1"}}"""))
        val base = client.normalize(server.url("/").toString())
        val tok1 = client.authenticate(base, "user", "pass1")
        client.commitSession(base, "user", tok1, "pass1")

        // A store whose SECOND updateData fails: write #1 is the token save,
        // #2 is exactly the token-restore put of the rollback (the password
        // save dies in the cipher before any write).
        val flaky = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
            by secretsStore {
            var failWriteNumber = Int.MAX_VALUE
            private var writes = 0
            override suspend fun updateData(
                transform: suspend (androidx.datastore.preferences.core.Preferences) ->
                    androidx.datastore.preferences.core.Preferences,
            ): androidx.datastore.preferences.core.Preferences {
                writes += 1
                if (writes == failWriteNumber) throw java.io.IOException("storage hiccup")
                return secretsStore.updateData(transform)
            }
        }
        val countingCipher = object : org.readaloud.app.data.local.prefs.SecretCipher {
            private val delegate = org.readaloud.app.data.local.prefs.JvmSecretCipher()
            private var encrypts = 0
            override fun encrypt(plain: ByteArray): ByteArray {
                encrypts += 1
                if (encrypts >= 2) throw java.security.GeneralSecurityException("keystore gone")
                return delegate.encrypt(plain)
            }

            override fun decrypt(blob: ByteArray): ByteArray = delegate.decrypt(blob)
        }
        val brokenStore = org.readaloud.app.data.local.prefs.SecureSecretStore(flaky, countingCipher)
        val brokenJson = Json { ignoreUnknownKeys = true }
        val brokenApi = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder)).build())
            .addConverterFactory(brokenJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val brokenClient = AbsClient(brokenApi, brokenJson, dataStore, tokenHolder, hostHolder, brokenStore)
        // Write #1 = token save; #2 = the password save's updateData (the
        // cipher throws inside its transform); #3 = exactly the token RESTORE.
        flaky.failWriteNumber = 3
        try {
            brokenClient.commitSession(base, "user", "tok2", "pass2")
            fail("expected the commit to fail")
        } catch (e: Exception) {
            // either the keystore failure or the restore failure propagates
        }

        // The new token did NOT survive the rolled-back URL: the failed
        // restore deleted it -> re-auth on the next cold start.
        assertEquals(SecretRead.Absent, secretStore.read(SecretKey.TOKEN))
        // The URL/user rolled back; the in-memory holder keeps the OLD token
        // (a failed commit never publishes new credentials).
        assertEquals(base, dataStore.data.firstOrNull()?.get(stringPreferencesKey("abs_url")))
        assertEquals("tok1", tokenHolder.token.value)
    }

    /**
     * Review MINOR-2 (a): an UNREADABLE token snapshot skips the restore, so
     * when the token save already succeeded the NEW token would sit under the
     * OLD URL after the rollback. The URL must therefore be CLEARED (forcing
     * a fresh sign-in), never rolled back to the old host in that state.
     */
    @Test
    fun unreadableTokenSnapshotWithSavedTokenClearsTheUrlInsteadOfRollingItBack() = runTest {
        // A working session: URL committed, tok1/pass1 stored.
        server.enqueue(jsonResponse("""{"user":{"token":"tok1"}}"""))
        val base = client.normalize(server.url("/").toString())
        val tok1 = client.authenticate(base, "user", "pass1")
        client.commitSession(base, "user", tok1, "pass1")

        // A store whose FIRST read fails: rawBlob(TOKEN) -> Unreadable
        // (rawBlob(PASSWORD), the second read, still works).
        val flaky = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
            by secretsStore {
            var failFirstRead = false
            override val data: kotlinx.coroutines.flow.Flow<androidx.datastore.preferences.core.Preferences> =
                flow {
                    if (failFirstRead) {
                        failFirstRead = false
                        throw java.io.IOException("read hiccup")
                    }
                    emit(secretsStore.data.first())
                }

        }
        // The cipher fails on the SECOND encrypt: the token save succeeds, the
        // password save fails -> rollback with a saved token, unknown previous.
        val countingCipher = object : org.readaloud.app.data.local.prefs.SecretCipher {
            private val delegate = org.readaloud.app.data.local.prefs.JvmSecretCipher()
            private var encrypts = 0
            override fun encrypt(plain: ByteArray): ByteArray {
                encrypts += 1
                if (encrypts >= 2) throw java.security.GeneralSecurityException("keystore gone")
                return delegate.encrypt(plain)
            }

            override fun decrypt(blob: ByteArray): ByteArray = delegate.decrypt(blob)
        }
        val brokenStore = org.readaloud.app.data.local.prefs.SecureSecretStore(flaky, countingCipher)
        val brokenJson = Json { ignoreUnknownKeys = true }
        val brokenApi = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder)).build())
            .addConverterFactory(brokenJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val brokenClient = AbsClient(brokenApi, brokenJson, dataStore, tokenHolder, hostHolder, brokenStore)
        flaky.failFirstRead = true
        try {
            brokenClient.commitSession(base, "user", "tok2", "pass2")
            fail("expected the commit to fail")
        } catch (e: java.security.GeneralSecurityException) {
            // expected
        }

        // The NEW token blob stayed (its previous value was unreadable — the
        // rollback must not guess), so the OLD URL must be gone, never paired
        // with tok2: a cold start forces a fresh sign-in instead of sending
        // server B's token to server A. (The raw blob presence is checked
        // directly: it was written with a different test cipher key, so a
        // decrypted read would report Corrupt and delete it.)
        assertNotNull(secretsStore.data.firstOrNull()?.get(SecretKey.TOKEN.storageKey))
        assertNull(dataStore.data.firstOrNull()?.get(stringPreferencesKey("abs_url")))
        // The password snapshot still restored.
        assertEquals(SecretRead.Value("pass1"), secretStore.read(SecretKey.PASSWORD))
        assertEquals("tok1", tokenHolder.token.value)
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

    /** H11: endpoints that return Response<T> carry a 401 in the response, not an exception. */
    @Test
    fun response401OnUploadTriggersReloginThenRetries() = runTest {
        seedStoredSession()
        server.enqueue(MockResponse().setResponseCode(401)) // upload rejected
        server.enqueue(jsonResponse("""{"user":{"token":"tok2"}}""")) // silent re-login
        server.enqueue(MockResponse().setResponseCode(200)) // retried upload
        java.io.File(System.getProperty("java.io.tmpdir"), "abs-auth-test.txt")
            .writeText("data")
        val response = client.upload(
            title = "T",
            author = "A",
            libraryId = "lib",
            folderId = "fol",
            files = listOf(
                "f.txt" to java.io.File(System.getProperty("java.io.tmpdir"), "abs-auth-test.txt"),
            ),
        )
        response.body()?.close()
        assertTrue(response.isSuccessful)
        assertEquals(3, server.requestCount)
        assertEquals("tok2", tokenHolder.token.value)
    }

    /** M27/M28: reportProgress must check isSuccessful instead of swallowing failures. */
    @Test
    fun reportProgressThrowsOnFailedWrite() = runTest {
        seedStoredSession()
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
        try {
            client.reportProgress("item1", 1000, 2000)
            fail("expected AbsUnreachableException")
        } catch (e: AbsUnreachableException) {
            // expected
        }
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/me/progress/item1", request.path)
        val keys = assertValidProgressBody(request.body.readUtf8(), 1.0, 2.0)
        assertEquals(setOf("currentTime", "duration"), keys)
    }

    @Test
    fun reportProgress401RelogsInAndSucceeds() = runTest {
        seedStoredSession()
        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized")) // progress write rejected
        server.enqueue(jsonResponse("""{"user":{"token":"tok2"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("OK").setHeader("Content-Type", "text/plain"))
        client.reportProgress("item1", 1000, 2000)
        assertEquals(3, server.requestCount)
        assertEquals("tok2", tokenHolder.token.value)

        val first = server.takeRequest()
        val login = server.takeRequest()
        val retry = server.takeRequest()
        assertEquals("/login", login.path)
        assertEquals("PATCH", first.method)
        assertEquals("PATCH", retry.method)
        assertEquals("/api/me/progress/item1", first.path)
        assertEquals("/api/me/progress/item1", retry.path)
        val firstBody = first.body.readUtf8()
        val retryBody = retry.body.readUtf8()
        assertEquals("401 retry must resend the exact same valid body", firstBody, retryBody)
        assertEquals(setOf("currentTime", "duration"), assertValidProgressBody(firstBody, 1.0, 2.0))
        assertEquals(setOf("currentTime", "duration"), assertValidProgressBody(retryBody, 1.0, 2.0))
    }

    private fun assertValidProgressBody(
        raw: String,
        expectedCurrentTime: Double,
        expectedDuration: Double? = null,
    ): Set<String> {
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(raw).jsonObject
        assertEquals(expectedCurrentTime, obj["currentTime"]?.jsonPrimitive?.double ?: Double.NaN, 1e-9)
        assertTrue("currentTime must be a JSON number", obj["currentTime"]?.jsonPrimitive?.isString == false)
        assertTrue("isFinished must never be sent", "isFinished" !in obj)
        assertTrue("ebookLocation must never be sent", "ebookLocation" !in obj)
        assertTrue("mediaProgress wrapper must never be sent", "mediaProgress" !in obj)
        assertTrue("libraryItemId must not be sent in the single-item body", "libraryItemId" !in obj)
        if (expectedDuration != null) {
            assertEquals(expectedDuration, obj["duration"]?.jsonPrimitive?.double ?: Double.NaN, 1e-9)
            assertTrue(obj["duration"]?.jsonPrimitive?.isString == false)
        } else {
            assertTrue("unknown duration must be omitted: $raw", "duration" !in obj)
        }
        return obj.keys
    }

    /** M27: concurrent 401s single-flight ONE re-login; the waiter skips its own. */
    @Test
    fun concurrent401sPerformOnlyOneSilentRelogin() = runTest {
        seedStoredSession()
        val loginCount = AtomicInteger(0)
        val libraryRequests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/login" -> {
                        loginCount.incrementAndGet()
                        jsonResponse("""{"user":{"token":"tok-${loginCount.get()}"}}""")
                    }
                    path.startsWith("/api/libraries") -> {
                        if (libraryRequests.incrementAndGet() <= 2) {
                            MockResponse().setResponseCode(401)
                        } else {
                            jsonResponse("""{"libraries":[{"id":"lib1","name":"Main","folders":[]}]}""")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val results = (1..2).map {
            async { client.libraries() }
        }.awaitAll()
        assertEquals(listOf("lib1", "lib1"), results.map { it.libraries.first().id })
        assertEquals("exactly one silent re-login", 1, loginCount.get())
    }

    /** M28: a re-login that began before a disconnect aborts and never hits /login. */
    @Test
    fun disconnectAbortsAPendingRelogin() = runTest {
        seedStoredSession()
        val receivedFirst = CountDownLatch(1)
        val release = CountDownLatch(1)
        val loginCount = AtomicInteger(0)
        val librariesServed = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/login" -> {
                        loginCount.incrementAndGet()
                        jsonResponse("""{"user":{"token":"tok-x"}}""")
                    }
                    path.startsWith("/api/libraries") -> {
                        if (librariesServed.incrementAndGet() == 1) {
                            receivedFirst.countDown()
                            // Hold the request until the test has disconnected.
                            release.await(10, TimeUnit.SECONDS)
                            MockResponse().setResponseCode(401)
                        } else {
                            jsonResponse("""{"libraries":[{"id":"lib1","name":"Main","folders":[]}]}""")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        // An INDEPENDENT scope: a child failure would cancel the runTest job
        // even when await() catches it, and the abort is expected here.
        val result = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async { client.libraries() }
        assertTrue(receivedFirst.await(5, TimeUnit.SECONDS))
        client.invalidateSession()
        release.countDown()
        try {
            result.await()
            fail("expected AbsAuthException")
        } catch (e: AbsAuthException) {
            // expected: the abort, not a resurrected session
        }
        assertEquals("no login happened after the disconnect", 0, loginCount.get())
    }

    /** A parsed endpoint surfacing a non-401 HTTP error keeps the HttpException path. */
    @Test
    fun nonUnauthorizedHttpExceptionSurfaces() = runTest {
        seedStoredSession()
        server.enqueue(MockResponse().setResponseCode(500))
        try {
            client.libraries()
            fail("expected HttpException")
        } catch (e: HttpException) {
            assertEquals(500, e.code())
        }
    }
}
