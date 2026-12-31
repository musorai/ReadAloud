// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.prefs

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * F3.12 (S3/A24): the keyed secret store round-trips both ABS secrets, and a
 * decrypt failure DELETES the blob and reports [SecretRead.Corrupt] — never a
 * silent half-session, never an undecryptable plaintext left behind.
 */
class SecureSecretStoreTest {

    private fun store() = SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher())

    @Test
    fun savesAndReadsBothSecrets() = runTest {
        val store = store()
        store.save(SecretKey.PASSWORD, "pass1")
        store.save(SecretKey.TOKEN, "jwt1")
        assertEquals(SecretRead.Value("pass1"), store.read(SecretKey.PASSWORD))
        assertEquals(SecretRead.Value("jwt1"), store.read(SecretKey.TOKEN))
    }

    @Test
    fun absentIsReportedAsAbsent() = runTest {
        val store = store()
        assertEquals(SecretRead.Absent, store.read(SecretKey.TOKEN))
        assertNull(store.readSecret())
    }

    @Test
    fun deleteRemovesOnlyTheTargetKey() = runTest {
        val store = store()
        store.save(SecretKey.PASSWORD, "pass1")
        store.save(SecretKey.TOKEN, "jwt1")
        store.delete(SecretKey.TOKEN)
        assertEquals(SecretRead.Absent, store.read(SecretKey.TOKEN))
        assertEquals(SecretRead.Value("pass1"), store.read(SecretKey.PASSWORD))
    }

    @Test
    fun corruptBlobIsDeletedOnReadAndReportedAsCorrupt() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val store = SecureSecretStore(dataStore, JvmSecretCipher())
        // Raw garbage in the store: not decodable by the cipher.
        dataStore.updateData {
            it.toMutablePreferences().apply {
                this[SecretKey.TOKEN.storageKey] = "definitely-not-a-valid-blob!!!"
            }
        }
        assertEquals(SecretRead.Corrupt, store.read(SecretKey.TOKEN))
        // The corrupt blob is gone.
        assertEquals(SecretRead.Absent, store.read(SecretKey.TOKEN))
        // Other keys are unaffected; the password convenience path still works.
        store.saveSecret("pass1")
        assertEquals("pass1", store.readSecret())
    }

    /**
     * Minor 5: an unexpected cipher failure is NOT corruption — it propagates
     * and the stored blob stays (it may have been written concurrently by a
     * commit; deleting it would drop a good secret).
     */
    @Test
    fun unexpectedCipherFailurePropagatesAndKeepsTheBlob() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val flaky = object : SecretCipher {
            var fail = false
            override fun encrypt(plain: ByteArray): ByteArray = plain
            override fun decrypt(blob: ByteArray): ByteArray {
                if (fail) throw IllegalStateException("transient keystore hiccup")
                return blob
            }
        }
        val store = SecureSecretStore(dataStore, flaky)
        store.save(SecretKey.TOKEN, "tok1")
        flaky.fail = true
        try {
            store.read(SecretKey.TOKEN)
            error("expected the unexpected failure to propagate")
        } catch (e: IllegalStateException) {
            // expected
        }
        // The blob survived: a later read still returns the token.
        flaky.fail = false
        assertEquals(SecretRead.Value("tok1"), store.read(SecretKey.TOKEN))
    }
}
