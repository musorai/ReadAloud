package org.readaloud.app.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** In-memory [DataStore] for the Hilt test graph (replaces the real prefs store). */
class InMemoryPreferencesDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
    private val flow = MutableStateFlow(initial)

    /**
     * Test hook (UpdatesScanWorkerTest): when set, the NEXT [updateData]
     * fails ONCE with it and the hook resets itself, so a test models a
     * single broken write without leaking the failure into later tests.
     */
    var failUpdateData: Exception? = null

    override val data: Flow<Preferences> = flow.asStateFlow()

    override suspend fun updateData(block: suspend (Preferences) -> Preferences): Preferences {
        val failure = failUpdateData
        if (failure != null) {
            failUpdateData = null
            throw failure
        }
        val next = block(flow.value)
        flow.value = next
        return next
    }
}