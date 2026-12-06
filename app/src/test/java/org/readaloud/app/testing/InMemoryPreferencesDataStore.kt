package org.readaloud.app.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** In-memory [DataStore] for JVM tests of prefs-backed classes (AbsClient, secrets). */
class InMemoryPreferencesDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    private val flow = MutableStateFlow(initial)

    override val data: Flow<Preferences> = flow.asStateFlow()

    override suspend fun updateData(block: suspend (Preferences) -> Preferences): Preferences {
        val next = block(flow.value)
        flow.value = next
        return next
    }
}