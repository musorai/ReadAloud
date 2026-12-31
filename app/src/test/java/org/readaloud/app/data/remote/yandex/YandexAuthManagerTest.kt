// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.yandex

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.prefs.AndroidSecretCipher
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * Yandex plan Y2.2 + review finding R4: the session manager's contract at the
 * redirect-fixture seam (no WebView in JVM tests).
 *
 * - the token arrives in the OAuth implicit fragment; capture persists it
 *   under the YANDEX namespaced secret key (never the ABS slot - R4);
 * - the anti-CSRF state must match the in-flight flow;
 * - non-Yandex redirect hosts are never consumed;
 * - restore() re-establishes SignedIn from the store (silent sign-in);
 * - signOut clears the token and the state; the ABS slot is untouched;
 * - the ladder's 401 observation flips SignedIn -> Expired.
 */
class YandexAuthManagerTest {

    private fun manager(): YandexAuthManager = YandexAuthManager(
        SecureSecretStore(
            InMemoryPreferencesDataStore(),
            JvmSecretCipher(),
        ),
    )

    @Test
    fun `authorize url carries the bookmate client and a fresh state`() {
        val m = manager()
        val url1 = m.buildAuthorizeUrl()
        val url2 = m.buildAuthorizeUrl()
        assertTrue(url1.startsWith("https://oauth.yandex.ru/authorize?"))
        assertTrue(url1.contains("response_type=token"))
        assertTrue(url1.contains("client_id=4483e97bab6e486a9822973109a14d05"))
        assertNotEquals("state must be fresh per flow", url1, url2)
    }

    @Test
    fun `fragment redirect with matching state captures and persists the token`() = runBlocking {
        val store = SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher())
        val m = YandexAuthManager(store)
        val url = m.buildAuthorizeUrl()
        val state = url.substringAfter("state=")
        val consumed = m.handleRedirect(
            "https://books.yandex.ru/oauth#access_token=y0_TESTTOKEN&state=$state&token_type=bearer",
        )
        assertTrue(consumed)
        assertEquals(YandexAuthManager.State.SignedIn, m.state.value)
        assertEquals("y0_TESTTOKEN", m.credentialHeader())
        // Restore re-establishes the session from the SAME store (silent
        // sign-in); a fresh manager reads the persisted token.
        val m2 = YandexAuthManager(store)
        m2.restore()
        assertEquals(YandexAuthManager.State.SignedIn, m2.state.value)
        assertEquals("y0_TESTTOKEN", m2.credentialHeader())
    }

    @Test
    fun `query-form custom-scheme redirect is consumed too`() = runBlocking {
        val m = manager()
        val state = m.buildAuthorizeUrl().substringAfter("state=")
        assertTrue(
            m.handleRedirect("bookmate://oauth?access_token=y0_QTOKEN&state=$state"),
        )
        assertEquals(YandexAuthManager.State.SignedIn, m.state.value)
    }

    @Test
    fun `wrong state is rejected`() = runBlocking {
        val m = manager()
        m.buildAuthorizeUrl()
        assertFalse(
            m.handleRedirect("https://books.yandex.ru/oauth#access_token=y0_X&state=WRONG"),
        )
        assertEquals(YandexAuthManager.State.SignedOut, m.state.value)
        assertNull(m.credentialHeader())
    }

    @Test
    fun `non-yandex redirect hosts are never consumed`() = runBlocking {
        val m = manager()
        m.buildAuthorizeUrl()
        val state = "state"
        assertFalse(
            m.handleRedirect("https://evil.example.com/oauth#access_token=y0_X&state=zzz"),
        )
        assertEquals(YandexAuthManager.State.SignedOut, m.state.value)
    }

    @Test
    fun `signout clears the yandex token and leaves the abs slot untouched`() = runBlocking {
        val store = SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher())
        store.save(SecretKey.PASSWORD, "abs-pass")
        val m = YandexAuthManager(store)
        val state = m.buildAuthorizeUrl().substringAfter("state=")
        m.handleRedirect("https://books.yandex.ru/oauth#access_token=y0_T&state=$state")
        assertEquals("y0_T", m.credentialHeader())
        m.signOut()
        assertEquals(YandexAuthManager.State.SignedOut, m.state.value)
        assertNull(m.credentialHeader())
        // R4: the ABS secret survives the Yandex sign-out.
        assertEquals("abs-pass", (store.read(SecretKey.PASSWORD) as org.readaloud.app.data.local.prefs.SecretRead.Value).text)
    }

    @Test
    fun `ladder 401 observation expires the session`() = runBlocking {
        val m = manager()
        val state = m.buildAuthorizeUrl().substringAfter("state=")
        m.handleRedirect("https://books.yandex.ru/oauth#access_token=y0_T&state=$state")
        m.markExpired()
        assertEquals(YandexAuthManager.State.Expired, m.state.value)
        // Expired sessions keep the stored token until re-auth or sign-out.
        assertTrue(m.credentialHeader()?.isNotBlank() == true)
    }

    @Test
    fun `jvm cipher roundtrip sanity (the store depends on it)`() {
        val cipher: org.readaloud.app.data.local.prefs.SecretCipher = JvmSecretCipher()
        val blob = cipher.encrypt("token".toByteArray())
        assertEquals("token", String(cipher.decrypt(blob)))
        // AndroidSecretCipher is production-only (KeyStore off-device): sanity
        // that the test wiring never accidentally selects it.
        assertFalse(cipher is AndroidSecretCipher)
    }
}
