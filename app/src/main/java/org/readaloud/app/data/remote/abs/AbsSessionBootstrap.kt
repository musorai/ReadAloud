// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.readaloud.app.data.local.prefs.SecretKey
import org.readaloud.app.data.local.prefs.SecretRead
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.data.local.prefs.dataWithIoFallback
import org.readaloud.app.util.catching

/**
 * Outcome of the one-time session restore ([awaitReady]).
 */
sealed interface AbsSessionRestore {
    /** Token and host restored; the user is signed in. */
    data object Restored : AbsSessionRestore

    /** No stored session (or nothing restorable); holders stay empty. */
    data object NoSession : AbsSessionRestore

    /**
     * The stored token blob could not be decrypted (Keystore key lost). The
     * blob was deleted; the caller must surface UNAUTHORIZED, not a silent
     * half-session (plan F3.9).
     */
    data object Unauthenticated : AbsSessionRestore
}

/**
 * Restores the stored Audiobookshelf session in ANY process (plan F3.1, H10):
 * the application process, a WorkManager worker process and the playback queue
 * build all call [awaitReady] before their first ABS request. The work runs
 * once per process; later calls return the recorded outcome immediately.
 *
 * On the way it performs the two one-time migrations that must keep existing
 * users signed in:
 * - F3.9: the JWT is copied from the plain settings DataStore into the
 *   Keystore-backed [SecureSecretStore] (copy-then-delete; the plain key is
 *   removed only after the encrypted copy succeeded);
 * - F3.3 (D6, A15): a stored scheme-less URL is rewritten once to `http://`,
 *   which is what it resolved to before the https default existed.
 */
@Singleton
class AbsSessionBootstrap @Inject constructor(
    private val tokenHolder: AbsTokenHolder,
    private val hostHolder: AbsHostHolder,
    private val secretStore: SecureSecretStore,
    private val dataStore: DataStore<Preferences>,
) {
    private val once = Mutex()

    /** One-time marker for the scheme-less URL migration (B1). */
    private val KEY_URL_MIGRATED = booleanPreferencesKey("abs_url_migrated")

    @Volatile
    private var outcome: AbsSessionRestore? = null

    suspend fun awaitReady(): AbsSessionRestore {
        outcome?.let { return it }
        return once.withLock {
            outcome ?: withContext(Dispatchers.IO) {
                // Keystore work and file IO must never run on the caller's
                // main dispatcher (minor 6).
                restore()
            }.also { outcome = it }
        }
    }

    /** Test hook: forget the recorded outcome so a fresh store is restored again. */
    fun resetForTest() {
        outcome = null
    }

    private suspend fun restore(): AbsSessionRestore {
        migratePlainToken()
        migrateSchemeLessUrl()

        // Re-check MINOR-3: ONE snapshot for URL and legacy token, so the two
        // reads cannot disagree (a concurrent disconnect/commit between them
        // used to leave a URL restored with no token, or vice versa).
        val prefs = dataStore.dataWithIoFallback().first()
        val url = prefs[AbsPrefs.URL].orEmpty()
        if (url.isBlank()) {
            tokenHolder.set(null)
            hostHolder.set(null)
            return AbsSessionRestore.NoSession
        }
        val tokenRead = secretStore.read(SecretKey.TOKEN)
        return when (val token = tokenRead) {
            is SecretRead.Value -> {
                tokenHolder.set(token.text)
                hostHolder.set(url)
                AbsSessionRestore.Restored
            }
            SecretRead.Absent -> {
                // Pre-migration crash (plain token copied nowhere yet) or an
                // interrupted copy: fall back to the legacy plain token so the
                // user is not forced out. A configured URL with NO token at
                // all is a session the user must renew -> Unauthenticated,
                // which Settings shows as UNAUTHORIZED (minor 8).
                val legacy = prefs[AbsPrefs.LEGACY_TOKEN]
                if (legacy.isNullOrBlank()) {
                    tokenHolder.set(null)
                    hostHolder.set(null)
                    AbsSessionRestore.Unauthenticated
                } else {
                    tokenHolder.set(legacy)
                    hostHolder.set(url)
                    AbsSessionRestore.Restored
                }
            }
            SecretRead.Corrupt -> {
                // The corrupt blob is already deleted by SecureSecretStore.
                tokenHolder.set(null)
                hostHolder.set(null)
                AbsSessionRestore.Unauthenticated
            }
        }
    }

    /**
     * Copy-then-delete migration of the legacy plain JWT (F3.9). The plain key
     * is removed only after the encrypted copy succeeded, so a Keystore failure
     * leaves the session intact for the next attempt.
     */
    private suspend fun migratePlainToken() {
        val legacy = dataStore.dataWithIoFallback().first()[AbsPrefs.LEGACY_TOKEN]
        if (legacy.isNullOrBlank()) return
        val copied = catching { secretStore.save(SecretKey.TOKEN, legacy) }.isSuccess
        if (copied) {
            dataStore.edit { it.remove(AbsPrefs.LEGACY_TOKEN) }
        }
    }

    /**
     * One-time migration of a stored scheme-less URL to `http://` (D6, A15):
     * that is what such an URL resolved to before the https default existed,
     * so rewriting keeps every existing user on their working server. The
     * boolean marker makes it strictly one-time (B1): NEW sessions always
     * store an explicit scheme (commitSession takes the normalized base), so
     * after the marker is set the migration never runs again and can never
     * downgrade a fresh https session to http.
     *
     * Re-check MINOR-3: the stored URL is read INSIDE the `edit {}` — the
     * earlier read-it-then-edit-it window let a commit racing the migration
     * overwrite a freshly stored explicit-scheme URL with a rewrite of the
     * STALE scheme-less value.
     */
    private suspend fun migrateSchemeLessUrl() {
        if (dataStore.dataWithIoFallback().first()[KEY_URL_MIGRATED] == true) return
        dataStore.edit { prefs ->
            val stored = prefs[AbsPrefs.URL]
            if (!stored.isNullOrBlank() && !AbsUrls.hasScheme(stored)) {
                prefs[AbsPrefs.URL] = AbsUrls.withHttpScheme(stored)
            }
            prefs[KEY_URL_MIGRATED] = true
        }
    }
}
