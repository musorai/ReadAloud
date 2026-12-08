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
     * Test hook (UpdatesScanWorkerTest): when set, the next [updateData] fails
     * with it - modeling a broken store for the worker's retry mapping.
     * Cleared by hand in the test's @Before.
     */
    var failUpdateData: Exception? = null

    override val data: Flow<Preferences> = flow.asStateFlow()

    override suspend fun updateData(block: suspend (Preferences) -> Preferences): Preferences {
        failUpdateData?.let { throw it }
        val next = block(flow.value)
        flow.value = next
        return next
    }
}