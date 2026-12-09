package org.readaloud.app.data.local.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

internal val Context.secretsDataStore: DataStore<Preferences> by preferencesDataStore(name = "secrets")

/**
 * Encrypted secret storage (AndroidKeyStore AES-GCM via [SecretCipher],
 * ciphertext in the secrets DataStore).
 *
 * Keyed API (Yandex plan Y2.1, review finding R4): secrets are namespaced by
 * [SecretKeys] so multiple providers can store credentials without
 * collision - the store previously held exactly one slot (the ABS password),
 * and a second consumer writing "via the store" would have overwritten it.
 * The ABS-password methods are kept as the legacy entry points and delegate
 * to the keyed ones with [SecretKeys.ABS_PASSWORD]; ABS call sites are
 * unchanged.
 */
@Singleton
class SecureSecretStore @Inject constructor(
    @org.readaloud.app.di.SecretsDataStore private val dataStore: DataStore<Preferences>,
    private val cipher: SecretCipher,
) {

    /** Namespaced secret keys; never invent one outside this object. */
    object SecretKeys {
        const val ABS_PASSWORD = "abs_password"
        const val YANDEX_BOOKS_TOKEN = "yandex_books_token"
    }

    suspend fun saveSecret(clear: String) = saveSecret(SecretKeys.ABS_PASSWORD, clear)

    suspend fun saveSecret(key: String, clear: String) {
        dataStore.edit { it[stringPreferencesKey(key)] = SecretBlob.encode(cipher.encrypt(clear.toByteArray())) }
    }

    suspend fun readSecret(): String? = readSecret(SecretKeys.ABS_PASSWORD)

    suspend fun readSecret(key: String): String? {
        val stored = dataStore.data.first()[stringPreferencesKey(key)] ?: return null
        return runCatching { String(cipher.decrypt(SecretBlob.decode(stored))) }.getOrNull()
    }

    suspend fun deleteSecret() = deleteSecret(SecretKeys.ABS_PASSWORD)

    suspend fun deleteSecret(key: String) {
        dataStore.edit { it.remove(stringPreferencesKey(key)) }
    }
}