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
 * Stores the Audiobookshelf password encrypted with an AndroidKeyStore AES-GCM
 * key. Silent re-login needs the password at rest (the server has no refresh
 * tokens); the Keystore key never leaves the hardware-backed store.
 */
@Singleton
class SecureSecretStore @Inject constructor(
    @org.readaloud.app.di.SecretsDataStore private val dataStore: DataStore<Preferences>,
    private val cipher: SecretCipher,
) {

    suspend fun saveSecret(clear: String) {
        dataStore.edit { it[KEY_SECRET] = SecretBlob.encode(cipher.encrypt(clear.toByteArray())) }
    }

    suspend fun readSecret(): String? {
        val stored = dataStore.data.first()[KEY_SECRET] ?: return null
        return runCatching { String(cipher.decrypt(SecretBlob.decode(stored))) }.getOrNull()
    }

    suspend fun deleteSecret() {
        dataStore.edit { it.remove(KEY_SECRET) }
    }

    private companion object {
        val KEY_SECRET = stringPreferencesKey("abs_password")
    }
}