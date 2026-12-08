package org.readaloud.app.data.local.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import org.readaloud.app.domain.model.BookSource

/**
 * Dedicated store for the updates scan baselines (plan Task 15.3, F8.2). Kept
 * out of the settings store: baselines are scan machinery, not user
 * preferences.
 */
val Context.updatePrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "update_prefs")

/**
 * Epoch millis of the last completed pre-F8 scan; the upgrade seed. F8.2 made
 * the baselines per-source ([baselineKey]); this global key is no longer
 * advanced by the scanner. On a fresh install the first scan writes it once
 * (first-scan flood suppression) and every per-source baseline is seeded from
 * it; an upgraded install already carries it, so each source starts from the
 * last scan the previous release actually completed.
 */
val KEY_UPDATE_BASELINE = longPreferencesKey("baseline_scan_at")

/**
 * Epoch millis of the source's last completed scan (F8.2/H23): advanced only
 * after that source's `getNewReleases` succeeds completely (not `partial`,
 * not `fromCache`). Null means the source has never been scanned by this
 * release's scan logic - its first complete scan emits nothing.
 */
fun baselineKey(source: BookSource) = longPreferencesKey("baseline_source_${source.name}")
