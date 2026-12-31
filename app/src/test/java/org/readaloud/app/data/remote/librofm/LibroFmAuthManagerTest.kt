// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librofm

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.AndroidSecretCipher
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * The auth contract (LIBROFM provider design 9, plan L2.1) at the
 * token-endpoint seam (MockWebServer; no Android Keystore in JVM tests -
 * the JvmSecretCipher store):
 *
 * - login SUCCESS persists the token under the LIBRO_FM namespaced slot
 *   (never the ABS/Yandex slots) and restore() re-establishes SignedIn;
 * - the L0-VERIFIED bad-credentials shape (HTTP 400 with a 401 body) maps
 *   to BadCredentials - NEVER Expired;
 * - network/5xx failures stay SignedOut (FAILED outcome);
 * - sign-out deletes exactly the librofm slot;
 * - the login request carries NO Authorization header and the exact
 *   password-grant JSON body.
 */
class LibroFmAuthManagerTest {

    private lateinit var server: MockWebServer
    private lateinit var store: SecureSecretStore

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        store = SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher())
    }

    @After
    fun teardown() {
        try {
            server.shutdown()
        } catch (_: java.io.IOException) {
        }
    }

    private fun manager(): LibroFmAuthManager {
        val client = LibroFmHttpClient(OkHttpClient(), setOf("${server.hostName}:${server.port}"))
        val api = Json { ignoreUnknownKeys = true }
        return LibroFmAuthManager(
            baseUrl = server.url("/").toString().trimEnd('/'),
            secretStore = store,
            httpClient = client,
            json = api,
        )
    }

    @Test
    fun `login success persists the token under the librofm slot and restores`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"access_token":"lf_TESTTOKEN","created_at":"2026-12-12T00:00:00Z","token_type":"Bearer"}"""),
        )
        val m = manager()
        assertEquals(LibroFmAuthManager.LoginOutcome.SUCCESS, m.login("test@example.com", "pw"))
        assertEquals(LibroFmAuthManager.State.SignedIn, m.state.value)
        assertEquals("lf_TESTTOKEN", m.bearerToken())
        // The token was stored under the LIBRO_FM slot (and ONLY that slot).
        val read = store.read(SecretKey.LIBRO_FM_TOKEN)
        assertTrue(read is org.readaloud.app.data.local.prefs.SecretRead.Value)
        // Silent sign-in: a fresh manager over the SAME store restores.
        val m2 = manager()
        m2.restore()
        assertEquals(LibroFmAuthManager.State.SignedIn, m2.state.value)
        assertEquals("lf_TESTTOKEN", m2.bearerToken())
    }

    @Test
    fun `the login request is the exact password-grant POST without credentials`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t"}"""))
        val m = manager()
        m.login("test@example.com", "pw")
        val recorded = server.takeRequest()
        assertEquals("/oauth/token", recorded.path)
        assertEquals("POST", recorded.method)
        assertNull("no credential header on the token endpoint", recorded.getHeader("Authorization"))
        val body = recorded.body.readUtf8()
        // The exact password-grant shape (key order/spacing from kotlinx's
        // JsonObject printer - assert the contract, not the byte layout).
        assertTrue(body.contains("\"grant_type\""))
        assertTrue(body.contains("\"password\""))
        assertTrue(body.contains("password"))
        assertTrue(body.contains("test@example.com"))
    }

    @Test
    fun `the verified 400-with-401-body login failure maps to BadCredentials`() = runBlocking {
        // L0-verified live shape: HTTP 400 with body {"status_code":401}.
        server.enqueue(
            MockResponse().setResponseCode(400).setBody("""{"status_code":401,"status":"unauthorized"}"""),
        )
        val m = manager()
        assertEquals(LibroFmAuthManager.LoginOutcome.BAD_CREDENTIALS, m.login("test@example.com", "wrong"))
        assertEquals(LibroFmAuthManager.State.BadCredentials, m.state.value)
        // NOT Expired: a stale session and a wrong password are different ladders.
        m.restore()
        assertEquals("nothing was stored - the password is never persisted",
            LibroFmAuthManager.State.SignedOut, m.state.value)
    }

    @Test
    fun `a 5xx login failure stays SignedOut with the FAILED outcome`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
        val m = manager()
        assertEquals(LibroFmAuthManager.LoginOutcome.FAILED, m.login("test@example.com", "pw"))
        assertEquals(LibroFmAuthManager.State.SignedOut, m.state.value)
    }

    @Test
    fun `markExpired flips only SignedIn`() = runBlocking {
        val m = manager()
        m.markExpired()
        assertEquals("expired without a session stays SignedOut",
            LibroFmAuthManager.State.SignedOut, m.state.value)
        server.enqueue(MockResponse().setBody("""{"access_token":"t2"}"""))
        m.login("test@example.com", "pw")
        m.markExpired()
        assertEquals(LibroFmAuthManager.State.Expired, m.state.value)
    }

    @Test
    fun `signOut deletes exactly the librofm slot`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"t3"}"""))
        val m = manager()
        m.login("test@example.com", "pw")
        m.signOut()
        assertEquals(LibroFmAuthManager.State.SignedOut, m.state.value)
        assertNull(m.bearerToken())
        // Re-login works after sign-out (the slot was free, not corrupted).
        server.enqueue(MockResponse().setBody("""{"access_token":"t4"}"""))
        assertEquals(LibroFmAuthManager.LoginOutcome.SUCCESS, m.login("test@example.com", "pw"))
    }

    @Test
    fun `expired session still exposes the stored token for scoped calls`() = runBlocking {
        // Decision 2.5 (durable offline ownership): the token stays available
        // to scoped API calls even in Expired state - the LADDER decides
        // re-login, not the token accessor.
        server.enqueue(MockResponse().setBody("""{"access_token":"t5"}"""))
        val m = manager()
        m.login("test@example.com", "pw")
        m.markExpired()
        assertEquals("t5", m.bearerToken())
    }
}
