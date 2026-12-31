// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * In-memory [DataStore] for tests of prefs-backed classes. `updateData` is
 * serialized with a mutex, like PreferenceDataStore's atomic read-modify-write,
 * so tests can exercise concurrent single-edit updates realistically.
 */
class InMemoryPreferencesDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    private val flow = MutableStateFlow(initial)
    private val mutex = Mutex()

    override val data: Flow<Preferences> = flow.asStateFlow()

    override suspend fun updateData(block: suspend (Preferences) -> Preferences): Preferences =
        mutex.withLock {
            val next = block(flow.value)
            flow.value = next
            next
        }
}
