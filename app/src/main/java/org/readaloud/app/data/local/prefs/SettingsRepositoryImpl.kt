package org.readaloud.app.data.local.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.repository.SettingsRepository

internal val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsRepositoryImpl(private val dataStore: DataStore<Preferences>) : SettingsRepository {

    override val settings: Flow<AppSettings> = dataStore.data.map { prefs ->
        AppSettings(
            preferredSource = prefs[KEY_PREFERRED_SOURCE]
                ?.let { runCatching { SourcePreference.valueOf(it) }.getOrNull() }
                ?: SourcePreference.AUTO,
            browseSort = prefs[KEY_BROWSE_SORT]
                ?.let { runCatching { BrowseSort.valueOf(it) }.getOrNull() }
                ?: BrowseSort.NEWEST,
            playbackSpeed = prefs[KEY_PLAYBACK_SPEED] ?: 1.0f,
            skipIntervalSeconds = prefs[KEY_SKIP_INTERVAL] ?: 30,
            cacheLimitBytes = prefs[KEY_CACHE_LIMIT] ?: AppSettings.DEFAULT_CACHE_LIMIT_BYTES,
            autoCleanup = prefs[KEY_AUTO_CLEANUP] ?: true,
        )
    }

    override suspend fun setPreferredSource(preference: SourcePreference) {
        dataStore.edit { it[KEY_PREFERRED_SOURCE] = preference.name }
    }

    override suspend fun setBrowseSort(sort: BrowseSort) {
        dataStore.edit { it[KEY_BROWSE_SORT] = sort.name }
    }

    override suspend fun setPlaybackSpeed(speed: Float) {
        dataStore.edit { it[KEY_PLAYBACK_SPEED] = speed }
    }

    override suspend fun setSkipIntervalSeconds(seconds: Int) {
        dataStore.edit { it[KEY_SKIP_INTERVAL] = seconds }
    }

    override suspend fun setCacheLimitBytes(bytes: Long) {
        dataStore.edit { it[KEY_CACHE_LIMIT] = bytes }
    }

    override suspend fun setAutoCleanup(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_CLEANUP] = enabled }
    }

    private companion object {
        val KEY_PREFERRED_SOURCE = stringPreferencesKey("preferred_source")
        val KEY_BROWSE_SORT = stringPreferencesKey("browse_sort")
        val KEY_PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val KEY_SKIP_INTERVAL = intPreferencesKey("skip_interval_seconds")
        val KEY_CACHE_LIMIT = longPreferencesKey("cache_limit_bytes")
        val KEY_AUTO_CLEANUP = booleanPreferencesKey("auto_cleanup")
    }
}