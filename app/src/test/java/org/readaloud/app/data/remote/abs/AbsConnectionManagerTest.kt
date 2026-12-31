// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecretRead
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.TestSettingsRepository
import org.readaloud.app.domain.model.DownloadDestination
import retrofit2.Retrofit

/**
 * F3.12: restore from cold storage, the M26 atomic connect, the D6 insecure
 * fallback, the M25 status mapping, H8 library selection and the disconnect
 * clear (F3.9/F3.10).
 */
class AbsConnectionManagerTest {

    private lateinit var server: MockWebServer
    private lateinit var settingsStore: InMemoryPreferencesDataStore
    private lateinit var secretsStore: InMemoryPreferencesDataStore
    private lateinit var tokenHolder: AbsTokenHolder
    private lateinit var hostHolder: AbsHostHolder
    private lateinit var secretStore: SecureSecretStore
    private lateinit var settings: TestSettingsRepository
    private lateinit var client: AbsClient
    private lateinit var bootstrap: AbsSessionBootstrap
    private lateinit var manager: AbsConnectionManager

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        // TWO stores like production: settings vs Keystore-backed secrets.
        settingsStore = InMemoryPreferencesDataStore()
        secretsStore = InMemoryPreferencesDataStore()
        tokenHolder = AbsTokenHolder()
        hostHolder = AbsHostHolder()
        secretStore = SecureSecretStore(secretsStore, JvmSecretCipher())
        settings = TestSettingsRepository()
        val json = Json { ignoreUnknownKeys = true }
        val ok = OkHttpClient.Builder().addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder)).build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(ok)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        client = AbsClient(api, json, settingsStore, tokenHolder, hostHolder, secretStore)
        bootstrap = AbsSessionBootstrap(tokenHolder, hostHolder, secretStore, settingsStore)
    }

    /**
     * Builds the manager AFTER the test has seeded storage: the constructor
     * kicks off the one-time restore immediately (like Application.onCreate),
     * so seeding must precede construction.
     */
    private fun buildManager(): AbsConnectionManager =
        AbsConnectionManager(
            client, bootstrap, settings, tokenHolder, hostHolder, secretStore, settingsStore,
        ).also { manager = it }

    @After
    fun tearDown() = server.shutdown()

    private fun loginResponse(token: String): MockResponse =
        MockResponse()
            .setBody("""{"user":{"id":"u1","token":"$token","username":"user"}}""")
            .setHeader("Content-Type", "application/json")

    private fun librariesJson(vararg ids: String): MockResponse {
        val libraries = ids.joinToString(",") { id ->
            """{"id":"$id","name":"Lib $id","folders":[{"id":"$id-folder","fullPath":"/books"}]}"""
        }
        return MockResponse()
            .setBody("""{"libraries":[$libraries]}""")
            .setHeader("Content-Type", "application/json")
    }

    private suspend fun seedStoredSession(token: String = "stored") {
        settingsStore.updateData {
            it.toMutablePreferences().apply {
                this[stringPreferencesKey("abs_url")] = server.url("/").toString()
                this[stringPreferencesKey("abs_user")] = "user"
            }
        }
        secretStore.save(SecretKey.TOKEN, token)
        secretStore.save(SecretKey.PASSWORD, "pass")
    }

    private suspend fun storedPref(key: String): String? =
        settingsStore.data.firstOrNull()?.get(stringPreferencesKey(key))

    private suspend fun awaitStatus(target: AbsConnectionStatus, timeoutMs: Long = 5_000) {
        withTimeout(timeoutMs) {
            while (manager.state.value.status != target) delay(10)
        }
    }

    /** The init restore runs on Dispatchers.IO; wait until it has fetched libraries. */
    private suspend fun awaitRestoreSettled(timeoutMs: Long = 5_000) {
        withTimeout(timeoutMs) {
            while (manager.state.value.status == AbsConnectionStatus.DISCONNECTED) delay(10)
        }
        // CONNECTED is set before the library fetch lands; wait for the fetch.
        withTimeout(timeoutMs) {
            while (manager.state.value.libraries.isEmpty()) delay(10)
        }
    }

    @Test
    fun restoreFromColdStorageConnectsAndFetchesLibraries() = runBlocking {
        seedStoredSession()
        buildManager()
        server.enqueue(librariesJson("lib1"))

        awaitRestoreSettled()

        assertEquals(AbsConnectionStatus.CONNECTED, manager.state.value.status)
        assertEquals("stored", tokenHolder.token.value)
        assertEquals(server.url("/").host, hostHolder.host.value?.host)
        assertEquals("lib1", manager.state.value.libraries.single().id)
        // H8: the first library is persisted when none was stored.
        assertEquals("lib1", settings.state.value.absLibraryId)
        assertEquals("lib1-folder", settings.state.value.absFolderId)
    }

    @Test
    fun connectCommitsEverythingOnlyAfterLoginAndLibrariesSucceed() = runBlocking {
        buildManager()
        server.enqueue(loginResponse("newtok"))
        server.enqueue(librariesJson("libA", "libB"))

        val result = manager.connect(server.url("/").toString(), "user", "pass")

        assertTrue(result.isSuccess)
        assertEquals(AbsConnectionStatus.CONNECTED, manager.state.value.status)
        // M26: URL, user, token and secret are committed together, after both
        // steps succeeded.
        assertEquals(server.url("/").toString(), storedPref("abs_url"))
        assertEquals("user", storedPref("abs_user"))
        assertEquals(SecretRead.Value("newtok"), secretStore.read(SecretKey.TOKEN))
        assertEquals(SecretRead.Value("pass"), secretStore.read(SecretKey.PASSWORD))
        assertEquals("newtok", tokenHolder.token.value)
        // H8: the FIRST library becomes the persisted selection.
        assertEquals("libA", settings.state.value.absLibraryId)
        assertEquals("libA-folder", settings.state.value.absFolderId)
        assertEquals(listOf("libA", "libB"), manager.state.value.libraries.map { it.id })
    }

    @Test
    fun failedConnectNeverOverwritesAWorkingSession() = runBlocking {
        buildManager()
        server.enqueue(loginResponse("tokA"))
        server.enqueue(librariesJson("libA"))
        manager.connect(server.url("/").toString(), "user", "good")
        assertEquals(AbsConnectionStatus.CONNECTED, manager.state.value.status)
        val urlBefore = storedPref("abs_url")

        server.enqueue(MockResponse().setResponseCode(401)) // bad password
        val result = manager.connect(server.url("/").toString(), "user", "wrong")

        assertTrue(result.isFailure)
        // Minor 1: the still-working session keeps its status; the failure is
        // reported through the Result only.
        assertEquals(AbsConnectionStatus.CONNECTED, manager.state.value.status)
        // The previously working configuration is untouched.
        assertEquals(urlBefore, storedPref("abs_url"))
        assertEquals("tokA", tokenHolder.token.value)
        assertEquals(SecretRead.Value("good"), secretStore.read(SecretKey.PASSWORD))
    }

    @Test
    fun librariesFailureAfterSuccessfulLoginCommitsNothing() = runBlocking {
        buildManager()
        server.enqueue(loginResponse("newtok"))
        server.enqueue(MockResponse().setResponseCode(500)) // library fetch fails

        val result = manager.connect(server.url("/").toString(), "user", "pass")

        assertTrue(result.isFailure)
        assertEquals(AbsConnectionStatus.UNREACHABLE, manager.state.value.status)
        assertNull("URL not committed", storedPref("abs_url"))
        assertNull("user not committed", storedPref("abs_user"))
        assertEquals("token not committed", SecretRead.Absent, secretStore.read(SecretKey.TOKEN))
        assertEquals("secret not committed", SecretRead.Absent, secretStore.read(SecretKey.PASSWORD))
        assertNull("holders rolled back", tokenHolder.token.value)
        assertNull(hostHolder.host.value)
    }

    /**
     * B2, deterministic: an interceptor that rejects every https request with
     * SSLHandshakeException stands in for the untrusted-TLS case. The failed
     * attempt reports NEEDS_INSECURE_CONFIRM; the confirmed retry connects
     * over http and stores the http base.
     */
    @Test
    fun tlsFailureAsksForConfirmationThenConnectsOverHttp() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        val tlsRejectingOk = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().isHttps) {
                    throw javax.net.ssl.SSLHandshakeException(
                        "PKIX path building failed: untrusted certificate",
                    )
                }
                chain.proceed(chain.request())
            }
            .build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(tlsRejectingOk)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val tlsClient = AbsClient(api, json, settingsStore, tokenHolder, hostHolder, secretStore)
        manager = AbsConnectionManager(
            tlsClient, bootstrap, settings, tokenHolder, hostHolder, secretStore, settingsStore,
        )

        val httpsUrl = server.url("/").toString().replaceFirst("http://", "https://")
        val failed = manager.connect(httpsUrl, "user", "pass")
        assertTrue("expected a failure", failed.isFailure)
        assertEquals(AbsConnectionStatus.NEEDS_INSECURE_CONFIRM, manager.state.value.status)
        assertNull("nothing committed on the failed attempt", storedPref("abs_url"))

        // The user confirms the dialog: the SAME attempt retries over http.
        server.enqueue(loginResponse("tokHttp"))
        server.enqueue(librariesJson("lib1"))
        val insecure = manager.connectInsecure()
        assertTrue("insecure retry must succeed: ${insecure.exceptionOrNull()}", insecure.isSuccess)
        assertEquals(AbsConnectionStatus.CONNECTED, manager.state.value.status)
        // B1/B2: the stored URL is the http base, not the raw scheme-less entry.
        assertEquals("http://localhost:${server.port}/", storedPref("abs_url"))
        assertEquals("tokHttp", tokenHolder.token.value)
        assertEquals("http", hostHolder.host.value?.scheme)
    }

    /**
     * B1: a connect entered WITHOUT a scheme stores the explicit https base,
     * and the one-time migration marker keeps the bootstrap from downgrading
     * it to http on the next cold start.
     */
    @Test
    fun schemeLessConnectStoresHttpsUrlThatSurvivesRestart() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        // Rewrites https -> http so the plain MockWebServer can serve the
        // https-base request; the stores see the https base, as in production.
        val rewritingOk = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.isHttps) {
                    chain.proceed(request.newBuilder()
                        .url(request.url.newBuilder().scheme("http").build())
                        .build())
                } else {
                    chain.proceed(request)
                }
            }
            .addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder))
            .build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(rewritingOk)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val rewritingClient = AbsClient(api, json, settingsStore, tokenHolder, hostHolder, secretStore)
        bootstrap = AbsSessionBootstrap(tokenHolder, hostHolder, secretStore, settingsStore)
        manager = AbsConnectionManager(
            rewritingClient, bootstrap, settings, tokenHolder, hostHolder, secretStore, settingsStore,
        )

        server.enqueue(loginResponse("tokHttps"))
        server.enqueue(librariesJson("lib1"))
        // Scheme-less user entry, exactly the D6 default path.
        val result = manager.connect("localhost:${server.port}", "user", "pass")
        assertTrue("connect failed: ${result.exceptionOrNull()}", result.isSuccess)

        // The stored URL and the host holder carry the explicit scheme.
        assertEquals("https://localhost:${server.port}/", storedPref("abs_url"))
        assertEquals("https", hostHolder.host.value?.scheme)

        // Cold start: the bootstrap must NOT downgrade the fresh https entry.
        bootstrap.resetForTest()
        server.enqueue(librariesJson("lib1"))
        val restored = bootstrap.awaitReady()
        assertEquals(AbsSessionRestore.Restored, restored)
        assertEquals("still https after restart", "https://localhost:${server.port}/", storedPref("abs_url"))
        assertEquals("https", hostHolder.host.value?.scheme)
    }

    /**
     * M1: a disconnect while /login is in flight must win. The re-login is
     * aborted, the commit never happens, and the stores and holders stay as
     * the disconnect left them: empty.
     */
    @Test
    fun disconnectDuringLoginAbortsTheCommit() = runBlocking {
        seedStoredSession(token = "stale")
        buildManager()
        server.enqueue(librariesJson("lib1")) // restore's own fetch
        awaitRestoreSettled()

        val librariesHeld = java.util.concurrent.CountDownLatch(1)
        val loginHeld = java.util.concurrent.CountDownLatch(1)
        val librariesSeen = java.util.concurrent.CountDownLatch(1)
        val loginSeen = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/api/libraries") -> {
                        librariesSeen.countDown()
                        librariesHeld.await(10, TimeUnit.SECONDS)
                        MockResponse().setResponseCode(401)
                    }
                    path == "/login" -> {
                        loginSeen.countDown()
                        loginHeld.await(10, TimeUnit.SECONDS)
                        loginResponse("zombie-token")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val result = CoroutineScope(Dispatchers.IO).async {
            manager.refreshLibraries()
        }
        assertTrue(librariesSeen.await(5, TimeUnit.SECONDS))
        librariesHeld.countDown() // release the 401 -> the re-login starts
        assertTrue(loginSeen.await(5, TimeUnit.SECONDS))
        // /login is in flight: now disconnect.
        manager.disconnect()
        loginHeld.countDown() // release the login
        // The aborted re-login leaves the DISCONNECTED state the disconnect
        // set: re-check MINOR-1 drops the stale refresh result instead of
        // overwriting the status with UNAUTHORIZED.
        result.await()
        assertEquals(AbsConnectionStatus.DISCONNECTED, manager.state.value.status)
        assertNull(manager.state.value.lastConnectFailure)
        // The zombie session was never committed: holders and secrets stay as
        // the disconnect left them; the settings store keeps only the old
        // URL (its clearing lives behind clearAbsConnection, whose DataStore
        // write is covered by the E2E graph).
        assertNull(tokenHolder.token.value)
        assertNull(hostHolder.host.value)
        assertEquals(SecretRead.Absent, secretStore.read(SecretKey.TOKEN))
        assertEquals(SecretRead.Absent, secretStore.read(SecretKey.PASSWORD))
        assertNull("zombie user not committed", storedPref("abs_user"))
        assertNull("zombie legacy token not committed", storedPref("abs_token"))
        assertEquals("", settings.state.value.absUrl)
    }

    @Test
    fun tlsFailureClassifier() {
        assertTrue(AbsConnectionManager.isTlsFailure(SSLException("handshake")))
        assertTrue(
            AbsConnectionManager.isTlsFailure(
                RuntimeException(IOException(SSLException("nested"))),
            ),
        )
        assertFalse(AbsConnectionManager.isTlsFailure(java.net.ConnectException("refused")))
        assertFalse(AbsConnectionManager.isTlsFailure(java.io.IOException("timeout")))
    }

    @Test
    fun connectInsecureWithoutPendingAttemptFails() = runBlocking {
        buildManager()
        assertTrue(manager.connectInsecure().isFailure)
    }

    @Test
    fun refreshLibrariesMapsAuthFailureToUnauthorized() = runBlocking {
        seedStoredSession(token = "stale")
        server.enqueue(librariesJson("lib1")) // the restore's own library fetch
        buildManager()
        awaitRestoreSettled()

        // Now the server rejects the token and NO stored password exists
        // (Keystore loss scenario), so the re-login aborts -> UNAUTHORIZED.
        secretStore.delete(SecretKey.PASSWORD)
        server.enqueue(MockResponse().setResponseCode(401))

        manager.refreshLibraries()

        awaitStatus(AbsConnectionStatus.UNAUTHORIZED)
    }

    @Test
    fun signInAgainAfterUnauthorizedReconnects() = runBlocking {
        buildManager()
        // First a failure, then a successful re-auth (the "Sign in again" form).
        server.enqueue(MockResponse().setResponseCode(401))
        assertTrue(manager.connect(server.url("/").toString(), "user", "wrong").isFailure)
        assertEquals(AbsConnectionStatus.UNAUTHORIZED, manager.state.value.status)

        server.enqueue(loginResponse("fresh"))
        server.enqueue(librariesJson("lib1"))
        assertTrue(manager.connect(server.url("/").toString(), "user", "right").isSuccess)
        assertEquals(AbsConnectionStatus.CONNECTED, manager.state.value.status)
    }

    /**
     * Re-check MAJOR-1 (a): from UNAUTHORIZED the rejected token STAYS in the
     * holder, so the old `token != null` live-session check swallowed every
     * sign-in-again failure. A wrong password must be VISIBLE: the status
     * stays UNAUTHORIZED and the one-shot failure says why.
     */
    @Test
    fun signInAgainWithWrongPasswordSurfacesTheFailureInsteadOfStayingSilent() = runBlocking {
        seedStoredSession(token = "stale")
        // Restore: the library fetch is rejected AND the silent re-login too
        // (wrong stored password) -> UNAUTHORIZED, holder keeps "stale".
        server.enqueue(MockResponse().setResponseCode(401)) // restore's refreshLibraries
        server.enqueue(MockResponse().setResponseCode(401)) // restore's re-login
        buildManager()
        awaitStatus(AbsConnectionStatus.UNAUTHORIZED)
        assertEquals("stale", tokenHolder.token.value)

        // "Sign in again" with a wrong password.
        server.enqueue(MockResponse().setResponseCode(401))
        val result = manager.connect(server.url("/").toString(), "user", "wrong")

        assertTrue(result.isFailure)
        assertEquals(AbsConnectionStatus.UNAUTHORIZED, manager.state.value.status)
        assertEquals(
            "the form must show why the attempt failed",
            AbsConnectFailure.BAD_CREDENTIALS,
            manager.state.value.lastConnectFailure,
        )
        // The rejected token still sits in the holder (the MAJOR-1 premise);
        // nothing was committed behind the user's back.
        assertEquals("stale", tokenHolder.token.value)
        assertEquals(SecretRead.Value("pass"), secretStore.read(SecretKey.PASSWORD))
    }

    /**
     * Re-check MAJOR-1 (b): a TLS failure on the sign-in-again path must
     * ALWAYS reach the D6 insecure-confirmation fallback, never die behind the
     * stale UNAUTHORIZED status.
     */
    @Test
    fun signInAgainWithTlsFailureOffersTheInsecureFallback() = runBlocking {
        seedStoredSession(token = "stale")
        server.enqueue(MockResponse().setResponseCode(401)) // restore's refreshLibraries (http base)
        server.enqueue(MockResponse().setResponseCode(401)) // restore's re-login
        val json = Json { ignoreUnknownKeys = true }
        val tlsRejectingOk = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().isHttps) {
                    throw javax.net.ssl.SSLHandshakeException("PKIX path building failed: untrusted certificate")
                }
                chain.proceed(chain.request())
            }
            .build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(tlsRejectingOk)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val tlsClient = AbsClient(api, json, settingsStore, tokenHolder, hostHolder, secretStore)
        manager = AbsConnectionManager(
            tlsClient, bootstrap, settings, tokenHolder, hostHolder, secretStore, settingsStore,
        )
        awaitStatus(AbsConnectionStatus.UNAUTHORIZED)
        assertEquals("stale", tokenHolder.token.value)

        val httpsUrl = server.url("/").toString().replaceFirst("http://", "https://")
        val failed = manager.connect(httpsUrl, "user", "pass")

        assertTrue("expected a failure", failed.isFailure)
        assertEquals(
            "the TLS failure must reach the D6 fallback",
            AbsConnectionStatus.NEEDS_INSECURE_CONFIRM,
            manager.state.value.status,
        )
        assertNull("the dialog is the surface; no extra failure text", manager.state.value.lastConnectFailure)

        // Confirmed dialog: the same attempt retries over http and connects.
        server.enqueue(loginResponse("tokHttp"))
        server.enqueue(librariesJson("lib1"))
        assertTrue(manager.connectInsecure().isSuccess)
        assertEquals(AbsConnectionStatus.CONNECTED, manager.state.value.status)
    }

    /** A failed attempt clears its one-shot failure on the next attempt (MAJOR-1). */
    @Test
    fun newConnectAttemptClearsThePreviousFailure() = runBlocking {
        buildManager()
        server.enqueue(MockResponse().setResponseCode(401))
        manager.connect(server.url("/").toString(), "user", "wrong")
        assertEquals(AbsConnectFailure.BAD_CREDENTIALS, manager.state.value.lastConnectFailure)

        server.enqueue(loginResponse("tok"))
        server.enqueue(librariesJson("lib1"))
        manager.connect(server.url("/").toString(), "user", "right")
        assertNull(manager.state.value.lastConnectFailure)
    }

    /**
     * Review MAJOR-1 remainder: a sign-in-again that fails NON-TLS as
     * unreachable (mistyped URL / server down) must STAY on UNAUTHORIZED —
     * jumping to UNREACHABLE swaps the sign-in-again form for the configured
     * branch, so the failure text never shows. The form stays, the one-shot
     * text explains the failure.
     */
    @Test
    fun unreachableSignInAgainStaysOnTheSignInFormWithTheFailureText() = runBlocking {
        seedStoredSession(token = "stale")
        server.enqueue(MockResponse().setResponseCode(401)) // restore's refreshLibraries
        server.enqueue(MockResponse().setResponseCode(401)) // restore's re-login
        buildManager()
        awaitStatus(AbsConnectionStatus.UNAUTHORIZED)

        // The retry: the server answers 500 -> AbsUnreachableException.
        server.enqueue(MockResponse().setResponseCode(500))
        val result = manager.connect(server.url("/").toString(), "user", "pass")

        assertTrue(result.isFailure)
        assertEquals(
            "the sign-in-again form must stay visible",
            AbsConnectionStatus.UNAUTHORIZED,
            manager.state.value.status,
        )
        assertEquals(AbsConnectFailure.UNREACHABLE, manager.state.value.lastConnectFailure)
    }

    /**
     * Review N1: after a TLS failure the user CONFIRMS the insecure dialog;
     * when the http retry itself fails (wrong password), the failure must be
     * classified against the ORIGINAL status with its failure text — not
     * resurrect the dialog (pendingInsecure is already cleared: a dead dialog
     * whose Confirm does nothing).
     */
    @Test
    fun failedInsecureRetrySurfacesTheErrorWithoutADeadDialog() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        val tlsRejectingOk = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().isHttps) {
                    throw javax.net.ssl.SSLHandshakeException("PKIX path building failed: untrusted certificate")
                }
                chain.proceed(chain.request())
            }
            .build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(tlsRejectingOk)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val tlsClient = AbsClient(api, json, settingsStore, tokenHolder, hostHolder, secretStore)
        manager = AbsConnectionManager(
            tlsClient, bootstrap, settings, tokenHolder, hostHolder, secretStore, settingsStore,
        )

        val httpsUrl = server.url("/").toString().replaceFirst("http://", "https://")
        manager.connect(httpsUrl, "user", "pass")
        assertEquals(AbsConnectionStatus.NEEDS_INSECURE_CONFIRM, manager.state.value.status)

        // The confirmed http retry hits a WRONG PASSWORD.
        server.enqueue(MockResponse().setResponseCode(401))
        val retry = manager.connectInsecure()

        assertTrue(retry.isFailure)
        assertEquals(
            "the original pre-dialog status, not a resurrected dialog",
            AbsConnectionStatus.UNAUTHORIZED,
            manager.state.value.status,
        )
        assertEquals(AbsConnectFailure.BAD_CREDENTIALS, manager.state.value.lastConnectFailure)
        // No dead dialog: nothing is pending any more.
        assertTrue(manager.connectInsecure().isFailure)
    }

    /** Review N1: an unreachable http port after the confirm stays on the sign-in form. */
    @Test
    fun unreachableInsecureRetryFromUnauthorizedStaysOnTheForm() = runBlocking {
        seedStoredSession(token = "stale")
        server.enqueue(MockResponse().setResponseCode(401)) // restore's refreshLibraries
        server.enqueue(MockResponse().setResponseCode(401)) // restore's re-login
        val json = Json { ignoreUnknownKeys = true }
        val tlsRejectingOk = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().isHttps) {
                    throw javax.net.ssl.SSLHandshakeException("PKIX path building failed: untrusted certificate")
                }
                chain.proceed(chain.request())
            }
            .build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(tlsRejectingOk)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val tlsClient = AbsClient(api, json, settingsStore, tokenHolder, hostHolder, secretStore)
        manager = AbsConnectionManager(
            tlsClient, bootstrap, settings, tokenHolder, hostHolder, secretStore, settingsStore,
        )
        awaitStatus(AbsConnectionStatus.UNAUTHORIZED)

        val httpsUrl = server.url("/").toString().replaceFirst("http://", "https://")
        manager.connect(httpsUrl, "user", "pass")
        assertEquals(AbsConnectionStatus.NEEDS_INSECURE_CONFIRM, manager.state.value.status)

        // Confirm: the http port answers, but the server rejects (down/error).
        server.enqueue(MockResponse().setResponseCode(500))
        val retry = manager.connectInsecure()

        assertTrue(retry.isFailure)
        assertEquals(
            "back on the sign-in-again form",
            AbsConnectionStatus.UNAUTHORIZED,
            manager.state.value.status,
        )
        assertEquals(AbsConnectFailure.UNREACHABLE, manager.state.value.lastConnectFailure)
    }

    /**
     * Review M1: a refreshLibraries that started under the OLD session (the
     * restore-time fetch) must drop its result once a NEW session is
     * committed — the commit bumps the session generation, so the stale
     * refresh cannot overwrite the new session's library state, no matter how
     * slow the old server was.
     */
    @Test
    fun staleRefreshCannotOverwriteANewlyCommittedSession() = runBlocking {
        seedStoredSession(token = "stale")
        server.enqueue(librariesJson("lib-old")) // restore's own fetch
        buildManager()
        awaitRestoreSettled()
        assertEquals(listOf("lib-old"), manager.state.value.libraries.map { it.id })

        // A SLOW refresh for the old session is in flight (the old server is
        // slow to answer).
        val releaseOld = java.util.concurrent.CountDownLatch(1)
        val oldSeen = java.util.concurrent.CountDownLatch(1)
        val pastOld = java.util.concurrent.atomic.AtomicBoolean(false)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/login" -> loginResponse("newtok")
                    path.startsWith("/api/libraries") && !pastOld.getAndSet(true) -> {
                        oldSeen.countDown()
                        releaseOld.await(10, TimeUnit.SECONDS)
                        librariesJson("lib-old-stale")
                    }
                    path.startsWith("/api/libraries") -> librariesJson("lib-new")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val stale = CoroutineScope(Dispatchers.IO).async { manager.refreshLibraries() }
        assertTrue(oldSeen.await(5, TimeUnit.SECONDS))

        // While the old refresh hangs, the user signs in again (new session).
        assertTrue(manager.connect(server.url("/").toString(), "user", "pass").isSuccess)
        assertEquals(listOf("lib-new"), manager.state.value.libraries.map { it.id })

        // The old server finally answers its stale library list.
        releaseOld.countDown()
        stale.await()
        assertEquals(
            "the stale refresh must drop its result, not overwrite the new libraries",
            listOf("lib-new"),
            manager.state.value.libraries.map { it.id },
        )
        assertEquals(AbsConnectionStatus.CONNECTED, manager.state.value.status)
    }

    /** Review MAJOR-1 remainder: cancelling the dialog restores the previous status. */
    @Test
    fun cancellingTheInsecureDialogFromUnauthorizedRestoresTheForm() = runBlocking {
        seedStoredSession(token = "stale")
        server.enqueue(MockResponse().setResponseCode(401)) // restore's refreshLibraries
        server.enqueue(MockResponse().setResponseCode(401)) // restore's re-login
        val json = Json { ignoreUnknownKeys = true }
        val tlsRejectingOk = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().isHttps) {
                    throw javax.net.ssl.SSLHandshakeException("PKIX path building failed: untrusted certificate")
                }
                chain.proceed(chain.request())
            }
            .build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(tlsRejectingOk)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        val tlsClient = AbsClient(api, json, settingsStore, tokenHolder, hostHolder, secretStore)
        manager = AbsConnectionManager(
            tlsClient, bootstrap, settings, tokenHolder, hostHolder, secretStore, settingsStore,
        )
        awaitStatus(AbsConnectionStatus.UNAUTHORIZED)

        val httpsUrl = server.url("/").toString().replaceFirst("http://", "https://")
        manager.connect(httpsUrl, "user", "pass")
        assertEquals(AbsConnectionStatus.NEEDS_INSECURE_CONFIRM, manager.state.value.status)

        manager.cancelInsecureConfirm()
        assertEquals(
            "cancel must bring back the sign-in-again form, not DISCONNECTED",
            AbsConnectionStatus.UNAUTHORIZED,
            manager.state.value.status,
        )
        assertNull(manager.state.value.lastConnectFailure)
    }

    @Test
    fun disconnectClearsEveryStoreHolderAndRememberedDestination() = runBlocking {
        buildManager()
        server.enqueue(loginResponse("tokA"))
        server.enqueue(librariesJson("libA"))
        manager.connect(server.url("/").toString(), "user", "pass")
        assertEquals(AbsConnectionStatus.CONNECTED, manager.state.value.status)
        settings.state.value = settings.state.value.copy(
            downloadDestination = DownloadDestination.SERVER,
            rememberDownloadDestination = true,
        )
        settingsStore.updateData {
            it.toMutablePreferences().apply { this[stringPreferencesKey("abs_token")] = "leftover" }
        }

        manager.disconnect()

        assertEquals(AbsConnectionStatus.DISCONNECTED, manager.state.value.status)
        assertTrue(manager.state.value.libraries.isEmpty())
        assertNull(tokenHolder.token.value)
        assertNull(hostHolder.host.value)
        assertEquals(SecretRead.Absent, secretStore.read(SecretKey.TOKEN))
        assertEquals(SecretRead.Absent, secretStore.read(SecretKey.PASSWORD))
        assertNull(storedPref("abs_user"))
        assertNull(storedPref("abs_token"))
        // F3.9: the remembered download destination goes with the connection.
        // (absUrl/library/folder live behind the settings repository, whose
        // clearAbsConnection writes them in ONE edit; the unit fake asserts its
        // state, the DataStore wiring is covered by the E2E tests.)
        assertEquals("", settings.state.value.absUrl)
        assertEquals("", settings.state.value.absLibraryId)
        assertEquals("", settings.state.value.absFolderId)
        assertEquals(DownloadDestination.ASK, settings.state.value.downloadDestination)
        assertFalse(settings.state.value.rememberDownloadDestination)
    }

    @Test
    fun selectLibraryPersistsLibraryAndFirstFolderInOneEdit() = runBlocking {
        buildManager()
        server.enqueue(loginResponse("tokA"))
        server.enqueue(librariesJson("libA", "libB"))
        manager.connect(server.url("/").toString(), "user", "pass")
        assertEquals("libA", settings.state.value.absLibraryId)

        // Switching persists the library AND its first folder together (M29).
        manager.selectLibrary("libB")
        assertEquals("libB", settings.state.value.absLibraryId)
        assertEquals("libB-folder", settings.state.value.absFolderId)
        manager.selectLibrary("libA")
        assertEquals("libA", settings.state.value.absLibraryId)
        assertEquals("libA-folder", settings.state.value.absFolderId)
    }

    @Test
    fun cancelInsecureConfirmReturnsToDisconnected() = runBlocking {
        buildManager()
        server.enqueue(loginResponse("tokA"))
        server.enqueue(MockResponse().setResponseCode(500)) // libraries fail -> UNREACHABLE
        assertTrue(manager.connect(server.url("/").toString(), "user", "pass").isFailure)

        manager.cancelInsecureConfirm()
        assertEquals(AbsConnectionStatus.DISCONNECTED, manager.state.value.status)
    }
}
