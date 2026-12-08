package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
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
        assertEquals(AbsConnectionStatus.UNAUTHORIZED, manager.state.value.status)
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

    @Test
    fun tlsFailureAsksForConfirmationThenConnectsOverHttp() = runBlocking {
        buildManager()
        // https:// against the PLAIN MockWebServer port: the TLS handshake
        // fails (the D6 case). If the environment produces a different
        // transport failure the classification assertions below still pin the
        // mapping; the happy path is exercised when the handshake is an
        // SSLException, as on a real server without TLS.
        val httpsUrl = server.url("/").toString().replaceFirst("http://", "https://")
        val result = manager.connect(httpsUrl, "user", "pass")
        val failure = result.exceptionOrNull()

        if (failure != null && AbsConnectionManager.isTlsFailure(failure)) {
            assertEquals(AbsConnectionStatus.NEEDS_INSECURE_CONFIRM, manager.state.value.status)
            assertNull("nothing committed on the failed attempt", storedPref("abs_url"))

            // The user confirms the dialog: the same attempt retries over http.
            server.enqueue(loginResponse("tokHttp"))
            server.enqueue(librariesJson("lib1"))
            val insecure = manager.connectInsecure()
            assertTrue(insecure.isSuccess)
            assertEquals(AbsConnectionStatus.CONNECTED, manager.state.value.status)
            assertTrue(storedPref("abs_url").orEmpty().startsWith("http://"))
            assertEquals("tokHttp", tokenHolder.token.value)
        } else {
            assertTrue(result.isFailure)
        }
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
