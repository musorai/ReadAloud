// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * Preference keys of the settings DataStore shared by [AbsClient],
 * [AbsConnectionManager] and [AbsSessionBootstrap]. One declaration instead of
 * a private companion per class, so the settings repository, the client and the
 * bootstrap can never drift apart on a key name.
 *
 * `abs_url` and `abs_user` are also read/written by SettingsRepositoryImpl
 * (settings screen) — the key names are part of the stored format and must not
 * change. `abs_token` is LEGACY: the JWT moved into the Keystore-encrypted
 * [org.readaloud.app.data.local.prefs.SecureSecretStore] (plan F3.9); the plain
 * key exists only until the copy-then-delete migration removes it.
 */
internal object AbsPrefs {
    val URL = stringPreferencesKey("abs_url")
    val USER = stringPreferencesKey("abs_user")
    val LEGACY_TOKEN = stringPreferencesKey("abs_token")
}
