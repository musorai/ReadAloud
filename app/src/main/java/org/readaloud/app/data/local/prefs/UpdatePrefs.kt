package org.readaloud.app.data.local.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore

/**
 * Dedicated store for the updates scan baseline (plan Task 15.3). Kept out of
 * the settings store: the baseline is scan machinery, not a user preference.
 */
val Context.updatePrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "update_prefs")

/** Epoch millis of the last completed scan; null means the first scan ever. */
val KEY_UPDATE_BASELINE = longPreferencesKey("baseline_scan_at")