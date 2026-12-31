// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.prefs

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import java.security.MessageDigest
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.isPrivateSource
import org.readaloud.app.domain.model.normalizedAccountKey

/**
 * Epoch millis of the last completed pre-F8 scan; the upgrade seed. F8.2 made
 * the baselines per-source ([baselineKey]); this global key is FROZEN - the
 * scanner never writes it again. The one-time copy into the per-source keys
 * happens on the first scan after the upgrade (see [KEY_BASELINES_SEEDED]).
 */
val KEY_UPDATE_BASELINE = longPreferencesKey("baseline_scan_at")

/**
 * The one-time per-source seeding marker (F8.2 review round): set after the
 * global baseline has been copied into the currently enabled sources' keys.
 * After it is set, a null per-source baseline can only mean a source that
 * was never scanned - its first complete scan records `now` and emits
 * nothing (flood suppression), whatever the stale global value says.
 */
val KEY_BASELINES_SEEDED = booleanPreferencesKey("baselines_seeded")

/**
 * Epoch millis of the source's last completed scan (F8.2/H23): advanced only
 * after that source's `getNewReleases` succeeds completely (not `partial`,
 * not `fromCache`). Null means the source has never been scanned by this
 * release's scan logic - its first complete scan emits nothing.
 */
fun baselineKey(source: BookSource) = longPreferencesKey("baseline_source_${source.name}")

/**
 * Account-scoped scan baseline. Public catalogues retain their stable legacy
 * key. ABS keys include only a digest of normalized URL/user/library identity;
 * a missing account fails closed and the old private key is never reused.
 */
fun baselineKey(source: BookSource, settings: AppSettings) = run {
    val account = source.normalizedAccountKey(
        settings.absUrl,
        settings.absUsername,
        settings.absLibraryId,
    ) ?: return@run null
    if (!source.isPrivateSource()) return@run baselineKey(source)
    val digest = MessageDigest.getInstance("SHA-256").digest(account.toByteArray())
        .joinToString("") { "%02x".format(it) }
    longPreferencesKey("baseline_source_${source.name}_$digest")
}
