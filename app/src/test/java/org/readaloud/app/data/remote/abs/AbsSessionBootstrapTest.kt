// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecretRead
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * F3.1 (H10) + the two one-time migrations that must keep existing users
 * signed in: the plain-token -> Keystore move (F3.9) and the scheme-less URL
 * -> http rewrite (F3.3, D6/A15).
 */
class AbsSessionBootstrapTest {

    private lateinit var settingsStore: InMemoryPreferencesDataStore
    private lateinit var secretsStore: InMemoryPreferencesDataStore
    private lateinit var tokenHolder: AbsTokenHolder
    private lateinit var hostHolder: AbsHostHolder
    private lateinit var secretStore: SecureSecretStore
    private lateinit var bootstrap: AbsSessionBootstrap

    @Before
    fun setUp() {
        // TWO stores, like production: the settings store (bootstrap + legacy
        // plain token) and the Keystore-backed secrets store are different
        // files; collapsing them into one would let the migration see its own
        // ciphertext under the legacy key.
        settingsStore = InMemoryPreferencesDataStore()
        secretsStore = InMemoryPreferencesDataStore()
        tokenHolder = AbsTokenHolder()
        hostHolder = AbsHostHolder()
        secretStore = SecureSecretStore(secretsStore, JvmSecretCipher())
        bootstrap = AbsSessionBootstrap(tokenHolder, hostHolder, secretStore, settingsStore)
    }

    private suspend fun storeString(key: String, value: String) {
        settingsStore.updateData {
            it.toMutablePreferences().apply { this[stringPreferencesKey(key)] = value }
        }
    }

    private suspend fun readStored(key: String): String? =
        settingsStore.data.first()[stringPreferencesKey(key)]

    @Test
    fun restoresSessionFromSecureToken() = runTest {
        storeString("abs_url", "http://myserver.example/")
        secretStore.save(SecretKey.TOKEN, "tok1")

        val outcome = bootstrap.awaitReady()

        assertEquals(AbsSessionRestore.Restored, outcome)
        assertEquals("tok1", tokenHolder.token.value)
        assertEquals("myserver.example", hostHolder.host.value?.host)
    }

    @Test
    fun migratesPlainTokenCopyThenDeleteAndStaysSignedIn() = runTest {
        storeString("abs_url", "http://myserver.example/")
        storeString("abs_token", "legacy-jwt")

        val outcome = bootstrap.awaitReady()

        // The user stays signed in, through the migrated token.
        assertEquals(AbsSessionRestore.Restored, outcome)
        assertEquals("legacy-jwt", tokenHolder.token.value)
        assertEquals(
            "token copied into the encrypted store",
            "legacy-jwt",
            (secretStore.read(SecretKey.TOKEN) as SecretRead.Value).text,
        )
        assertNull("no plaintext left behind", readStored("abs_token"))
    }

    @Test
    fun schemeLessStoredUrlIsMigratedToHttp() = runTest {
        storeString("abs_url", "myserver.example:8080/audiobooks")
        secretStore.save(SecretKey.TOKEN, "tok1")

        val outcome = bootstrap.awaitReady()

        assertEquals(AbsSessionRestore.Restored, outcome)
        // D6/A15: what a scheme-less URL resolved to before the https default
        // existed is http, so the migration keeps the session working.
        assertEquals(
            "http://myserver.example:8080/audiobooks/",
            readStored("abs_url"),
        )
        assertEquals("myserver.example", hostHolder.host.value?.host)
        assertEquals(8080, hostHolder.host.value?.port)
        assertEquals("http", hostHolder.host.value?.scheme)
    }

    @Test
    fun corruptTokenBlobIsDeletedAndReportsUnauthenticated() = runTest {
        storeString("abs_url", "http://myserver.example/")
        // A blob the cipher cannot decrypt (Keystore key lost, e.g. after a
        // backup restore): decode throws inside read().
        secretsStore.updateData {
            it.toMutablePreferences().apply {
                this[SecretKey.TOKEN.storageKey] = "garbage-not-base64!!!"
            }
        }

        val outcome = bootstrap.awaitReady()

        assertEquals(AbsSessionRestore.Unauthenticated, outcome)
        assertNull(tokenHolder.token.value)
        assertNull(hostHolder.host.value)
        // The corrupt blob is deleted; nothing undecryptable stays behind.
        assertEquals(SecretRead.Absent, secretStore.read(SecretKey.TOKEN))
    }

    @Test
    fun noStoredUrlMeansNoSession() = runTest {
        val outcome = bootstrap.awaitReady()
        assertEquals(AbsSessionRestore.NoSession, outcome)
        assertNull(tokenHolder.token.value)
        assertNull(hostHolder.host.value)
    }

    @Test
    fun aSecondRestoreIsIdempotentAndDoesNotResurrectRemovedTokens() = runTest {
        storeString("abs_url", "myserver.example")
        storeString("abs_token", "legacy-jwt")

        assertEquals(AbsSessionRestore.Restored, bootstrap.awaitReady())
        bootstrap.resetForTest()

        // A second restore sees the already-migrated state: URL has its
        // scheme, the plain token is gone, the encrypted token restores.
        assertEquals(AbsSessionRestore.Restored, bootstrap.awaitReady())
        assertTrue(
            readStored("abs_url").orEmpty().startsWith("http://"),
        )
        assertNull(readStored("abs_token"))
        assertEquals("legacy-jwt", tokenHolder.token.value)

        // Migration ran against the ALREADY migrated data: removing the token
        // and restoring again does not resurrect it from anywhere — a
        // configured URL without a token is UNAUTHORIZED, not "connected"
        // (minor 8).
        secretStore.delete(SecretKey.TOKEN)
        bootstrap.resetForTest()
        assertEquals(AbsSessionRestore.Unauthenticated, bootstrap.awaitReady())
        assertNull(tokenHolder.token.value)
        assertNull(hostHolder.host.value)
    }

    /**
     * B1: the scheme-less rewrite is strictly one-time. Once the marker is
     * set, a URL stored by a NEW session is never touched — the migration can
     * never downgrade a fresh https entry to http.
     */
    @Test
    fun migrationNeverRewritesAUrlStoredAfterTheMarker() = runTest {
        storeString("abs_url", "legacy.example") // scheme-less, stored by an old version
        secretStore.save(SecretKey.TOKEN, "tok1")
        bootstrap.awaitReady() // migrates to http://legacy.example/ and sets the marker

        // A later session stores a (pathologically scheme-less) URL; the
        // marker must keep the migration away from it.
        storeString("abs_url", "new.example")
        bootstrap.resetForTest()
        bootstrap.awaitReady()
        assertEquals("new.example", readStored("abs_url"))
    }
}
