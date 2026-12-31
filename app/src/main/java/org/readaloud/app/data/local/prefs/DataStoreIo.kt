// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch

/**
 * Read fallback for every DataStore (plan F3.10, finding M31). The factory-level
 * `ReplaceFileCorruptionHandler` covers a corrupt file; this covers the other
 * IO failures reading can raise (a read racing a replaced file and similar),
 * so a broken store degrades to defaults instead of crashing every consumer.
 */
fun DataStore<Preferences>.dataWithIoFallback(): Flow<Preferences> = data.catch { e ->
    if (e is IOException) emit(emptyPreferences()) else throw e
}
