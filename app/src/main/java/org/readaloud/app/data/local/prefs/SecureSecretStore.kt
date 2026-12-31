// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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

    /**
     * The Yandex Books OAuth token (Yandex plan Y2.1/Y2.2, review finding
     * R4): a namespaced slot of its own - never the ABS password or JWT
     * slots. Sign-out deletes exactly this key.
     */
    YANDEX_BOOKS_TOKEN(stringPreferencesKey("yandex_books_token")),

    /**
     * The libro.fm bearer token (LIBROFM provider design 9, plan L2.1): a
     * namespaced slot of its own - never the ABS or Yandex slots. Sign-out
     * deletes exactly this key. No refresh token exists (L0.4: the grant
     * returns access_token only) - the 401->Expired->re-login ladder is the
     * lifetime mechanism.
     */
    LIBRO_FM_TOKEN(stringPreferencesKey("libro_fm_token")),

    /**
     * The Litres session cookie document (LITRES_PROVIDER_DESIGN 7, plan
     * LI1.3): a versioned JSON array of whole cookies (name, value, domain,
     * path, expiresAt, secure, hostOnly) - a single string blob like every
     * other slot, namespaced so Litres sign-out deletes exactly this key.
     * Malformed or unsupported-version reads discard the document (the
     * session is simply gone; the Expired ladder re-authenticates).
     */
    LITRES_COOKIES(stringPreferencesKey("litres_cookies")),
}

/** Outcome of a keyed secret read; [Corrupt] means the blob was already deleted. */
sealed interface SecretRead {
    data class Value(val text: String) : SecretRead
    data object Absent : SecretRead

    /** The blob could not be decrypted (Keystore key lost, e.g. after a backup restore). */
    data object Corrupt : SecretRead
}

/**
 * Raw ciphertext snapshot for the commit rollback (review MINOR-4/M2). The
 * three arms matter: a read that FAILED (storage I/O) must not be treated as
 * [Absent] — the rollback would then DELETE a still-working token; it skips
 * the restore of that key instead.
 */
sealed interface SecretBlobRead {
    data class Blob(val value: String) : SecretBlobRead
    data object Absent : SecretBlobRead

    /** The store could not be read; the previous value is unknown. */
    data object Unreadable : SecretBlobRead
}

/**
 * Stores provider secrets (the ABS password and JWT, the Yandex Books OAuth
 * token) encrypted with an AndroidKeyStore AES-GCM key. Silent re-login needs
 * the password at rest (the server has no refresh tokens); the Keystore key
 * never leaves the hardware-backed store.
 *
 * A decrypt failure (plan F3.9, finding S3) deletes the blob and reports
 * [SecretRead.Corrupt] instead of pretending the secret is absent: the caller
 * turns that into a visible UNAUTHORIZED state, never a silent half-session.
 *
 * Yandex note (plan Y2.1, review finding R4): the Yandex token lives in its
 * own [SecretKey.YANDEX_BOOKS_TOKEN] slot - a second consumer can never
 * overwrite the ABS credentials, and Yandex sign-out deletes exactly its own
 * key.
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
        val stored = dataStore.dataWithIoFallback().first()[key.storageKey] ?: return SecretRead.Absent
        val decrypted = org.readaloud.app.util.catching {
            String(cipher.decrypt(SecretBlob.decode(stored)))
        }
        return decrypted.fold(
            onSuccess = { SecretRead.Value(it) },
            onFailure = { e ->
                // Minor 5: only real Keystore/cipher corruptions may delete the
                // blob, and only while it is still the failed one (a concurrent
                // commit may have replaced it); anything else propagates.
                if (!isKeystoreCorruption(e)) throw e
                dataStore.edit { prefs ->
                    if (prefs[key.storageKey] == stored) prefs.remove(key.storageKey)
                }
                SecretRead.Corrupt
            },
        )
    }

    /**
     * True for failures that mean the stored blob can never be decrypted
     * again: a bad authentication tag, an invalidated or missing Keystore key,
     * or an undecodable blob. Cause-chain aware.
     */
    private fun isKeystoreCorruption(e: Throwable): Boolean {
        var cause: Throwable? = e
        while (cause != null) {
            when (cause) {
                is javax.crypto.AEADBadTagException,
                is android.security.keystore.KeyPermanentlyInvalidatedException,
                is java.security.UnrecoverableKeyException,
                is java.security.InvalidKeyException,
                is IllegalArgumentException,
                -> return true
            }
            cause = cause.cause
        }
        return false
    }

    suspend fun delete(key: SecretKey) {
        dataStore.edit { it.remove(key.storageKey) }
    }

    /**
     * Raw ciphertext access on THIS store (review MINOR-4, security): the
     * commit rollback snapshots and restores blobs through here, so a failed
     * save can never write a "restored" value into the wrong DataStore (the
     * settings store), which previously let one server's token survive under
     * another server's URL.
     *
     * M2: reads the store DIRECTLY (no I/O fallback) so a failing read is
     * [SecretBlobRead.Unreadable], never a silent "absent" — an absent would
     * make the rollback delete a still-working token.
     */
    suspend fun rawBlob(key: SecretKey): SecretBlobRead {
        val stored = org.readaloud.app.util.catching {
            dataStore.data.first()[key.storageKey]
        }.getOrElse { return SecretBlobRead.Unreadable }
        return if (stored == null) SecretBlobRead.Absent else SecretBlobRead.Blob(stored)
    }

    /** Writes a snapshotted ciphertext back; null restores "absent". Throws on store failure. */
    internal suspend fun putRawBlob(key: SecretKey, blob: String?) {
        dataStore.edit { prefs ->
            if (blob != null) prefs[key.storageKey] = blob else prefs.remove(key.storageKey)
        }
    }

    // --- Password conveniences kept for the password-only call sites. ---

    suspend fun saveSecret(clear: String) = save(SecretKey.PASSWORD, clear)

    suspend fun readSecret(): String? = (read(SecretKey.PASSWORD) as? SecretRead.Value)?.text

    suspend fun deleteSecret() = delete(SecretKey.PASSWORD)
}
