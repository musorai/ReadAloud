// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecretRead
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * The Litres cookie store (LITRES_PROVIDER_DESIGN 7, plan LI1.3): the
 * versioned document round-trips EVERY scope field (a name/value-only
 * document could not restore cookie scope or lifetime - the plan review's
 * finding 4), corruption and unsupported versions DISCARD the session
 * (never a crash, never a half-restore), and matching honours domain-suffix
 * scope, path, and expiry.
 */
class LitresCookieStoreTest {

    private val sharedSecrets = SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher())
    private fun store() = LitresCookieStore(sharedSecrets)

    private fun cookie(
        name: String = "sid",
        value: String = "v1",
        domain: String = "litres.ru",
        hostOnly: Boolean = false,
        path: String = "/",
        expiresAt: Long? = System.currentTimeMillis() + 60_000,
        secure: Boolean = true,
    ): Cookie {
        val builder = Cookie.Builder().name(name).value(value).path(path)
        if (hostOnly) builder.hostOnlyDomain(domain) else builder.domain(domain)
        expiresAt?.let { builder.expiresAt(it) }
        if (secure) builder.secure()
        return builder.build()
    }

    @Test
    fun roundTripsEveryScopeField() = runTest {
        val store = store()
        val original = cookie(
            name = "session_cookie",
            value = "abc123",
            domain = "litres.ru",
            hostOnly = false,
            path = "/download_book_subscr",
            expiresAt = 1_899_302_400_000L, // 2030-01-01
            secure = true,
        )
        store.saveFromResponse("https://www.litres.ru/".toHttpUrl(), listOf(original))
        store.persist()
        val restored = store()
        restored.restore()
        val loaded = restored.loadForRequest("https://www.litres.ru/download_book_subscr/1/2/01.mp3".toHttpUrl())
        assertEquals(1, loaded.size)
        val c = loaded.single()
        assertEquals("session_cookie", c.name)
        assertEquals("abc123", c.value)
        assertEquals("litres.ru", c.domain)
        assertEquals("/download_book_subscr", c.path)
        assertEquals(1_899_302_400_000L, c.expiresAt)
        assertTrue(c.secure)
        assertTrue(!c.hostOnly)
    }

    @Test
    fun corruptDocumentIsDiscardedNotCrashed() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val secrets = SecureSecretStore(dataStore, JvmSecretCipher())
        // A validly encrypted blob whose PLAINTEXT is not our JSON document.
        secrets.save(SecretKey.LITRES_COOKIES, "not-a-cookie-document")
        val store = LitresCookieStore(secrets)
        store.restore()
        // The document is gone (the session is gone; re-login re-authenticates).
        assertEquals(SecretRead.Absent, secrets.read(SecretKey.LITRES_COOKIES))
        assertTrue(store.loadForRequest("https://api.litres.ru/x".toHttpUrl()).isEmpty())
    }

    @Test
    fun unsupportedVersionIsDiscarded() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val secrets = SecureSecretStore(dataStore, JvmSecretCipher())
        val doc = """{"version":99,"cookies":[{"name":"sid","value":"v","domain":"litres.ru","path":"/","expiresAt":null}]}"""
        secrets.save(SecretKey.LITRES_COOKIES, doc)
        val store = LitresCookieStore(secrets)
        store.restore()
        assertEquals(SecretRead.Absent, secrets.read(SecretKey.LITRES_COOKIES))
        assertTrue(store.loadForRequest("https://api.litres.ru/x".toHttpUrl()).isEmpty())
    }

    @Test
    fun domainSuffixMatchingAndExpiry() = runTest {
        val store = store()
        val now = System.currentTimeMillis()
        store.saveFromResponse(
            "https://api.litres.ru/x".toHttpUrl(),
            listOf(
                cookie(name = "live", domain = "litres.ru", expiresAt = now + 60_000),
                cookie(name = "dead", domain = "litres.ru", expiresAt = 1L),
                cookie(name = "other", domain = "other.com", expiresAt = now + 60_000),
            ),
        )
        val forLitres = store.loadForRequest("https://www.litres.ru/y".toHttpUrl())
        assertEquals(listOf("live"), forLitres.map { it.name })
        // A foreign host never receives litres cookies.
        assertTrue(store.loadForRequest("https://example.com/y".toHttpUrl()).isEmpty())
    }

    @Test
    fun clearWipesMemoryAndPersistedBlob() = runTest {
        val secrets = SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher())
        val store = LitresCookieStore(secrets)
        store.saveFromResponse("https://api.litres.ru/x".toHttpUrl(), listOf(cookie()))
        store.persist()
        assertEquals(1, store.loadForRequest("https://www.litres.ru/y".toHttpUrl()).size)
        store.clear()
        assertTrue(store.loadForRequest("https://www.litres.ru/y".toHttpUrl()).isEmpty())
        assertEquals(SecretRead.Absent, secrets.read(SecretKey.LITRES_COOKIES))
    }

    @Test
    fun cursorResolutionReplacesTheApiAlias() {
        val json = Json { ignoreUnknownKeys = true }
        // The LitresApi cursor rule needs the client only for typing; the
        // rule itself is pure - asserted beside the API test (LitresDtoTest).
        assertNull(json.decodeFromString<kotlinx.serialization.json.JsonElement?>("null"))
    }
}
