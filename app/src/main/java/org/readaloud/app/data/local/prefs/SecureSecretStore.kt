package org.readaloud.app.data.local.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/** Which secret a keyed [SecureSecretStore] call addresses. */
enum class SecretKey(val storageKey: Preferences.Key<String>) {
    /** The Audiobookshelf password (silent re-login; server has no refresh tokens). */
    PASSWORD(stringPreferencesKey("abs_password")),

    /**
     * The Audiobookshelf JWT (plan F3.9): moved out of the plain settings
     * DataStore into this Keystore-encrypted store. The legacy plain key is
     * removed by the copy-then-delete migration in AbsSessionBootstrap.
     */
    TOKEN(stringPreferencesKey("abs_token")),
}

/** Outcome of a keyed secret read; [Corrupt] means the blob was already deleted. */
sealed interface SecretRead {
    data class Value(val text: String) : SecretRead
    data object Absent : SecretRead

    /** The blob could not be decrypted (Keystore key lost, e.g. after a backup restore). */
    data object Corrupt : SecretRead
}

/**
 * Stores Audiobookshelf secrets (password, JWT) encrypted with an AndroidKeyStore
 * AES-GCM key. Silent re-login needs the password at rest (the server has no
 * refresh tokens); the Keystore key never leaves the hardware-backed store.
 *
 * A decrypt failure (plan F3.9, finding S3) deletes the blob and reports
 * [SecretRead.Corrupt] instead of pretending the secret is absent: the caller
 * turns that into a visible UNAUTHORIZED state, never a silent half-session.
 */
@Singleton
class SecureSecretStore @Inject constructor(
    @org.readaloud.app.di.SecretsDataStore private val dataStore: DataStore<Preferences>,
    private val cipher: SecretCipher,
) {

    suspend fun save(key: SecretKey, clear: String) {
        dataStore.edit { it[key.storageKey] = SecretBlob.encode(cipher.encrypt(clear.toByteArray())) }
    }

    suspend fun read(key: SecretKey): SecretRead {
        val stored = dataStore.data.first()[key.storageKey] ?: return SecretRead.Absent
        val decrypted = org.readaloud.app.util.catching {
            String(cipher.decrypt(SecretBlob.decode(stored)))
        }
        return when {
            decrypted.isSuccess -> SecretRead.Value(decrypted.getOrThrow())
            else -> {
                // Keystore loss: keep no undecryptable plaintext blob around.
                dataStore.edit { it.remove(key.storageKey) }
                SecretRead.Corrupt
            }
        }
    }

    suspend fun delete(key: SecretKey) {
        dataStore.edit { it.remove(key.storageKey) }
    }

    // --- Password conveniences kept for the password-only call sites. ---

    suspend fun saveSecret(clear: String) = save(SecretKey.PASSWORD, clear)

    suspend fun readSecret(): String? = (read(SecretKey.PASSWORD) as? SecretRead.Value)?.text

    suspend fun deleteSecret() = delete(SecretKey.PASSWORD)
}
