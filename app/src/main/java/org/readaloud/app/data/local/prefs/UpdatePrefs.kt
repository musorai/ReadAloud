package org.readaloud.app.data.local.prefs

import androidx.datastore.preferences.core.longPreferencesKey

/** Epoch millis of the last completed scan; null means the first scan ever. */
val KEY_UPDATE_BASELINE = longPreferencesKey("baseline_scan_at")
