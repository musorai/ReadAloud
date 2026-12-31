// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first

const val DEFAULT_SLEEP_REWIND_SECONDS = 30
const val SLEEP_REWIND_UNDO_WINDOW_MS = 5 * 60 * 1000L
const val SLEEP_REWIND_UNDO_TOLERANCE_MS = 2_000L

/** The pre-sleep checkpoint and its single-use, process-persistent Undo state. */
data class SleepRewindUndo(
    val rewoundFromMs: Long,
    val rewoundToMs: Long,
    val firedAtMs: Long,
    val bookId: String,
    val instanceId: String?,
    val consumed: Boolean,
)

/** Atomic Preferences DataStore adapter for the D12 sleep-rewind Undo record. */
class SleepRewindUndoStore(
    private val dataStore: DataStore<Preferences>,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    suspend fun recordSleepRewind(
        rewoundFromMs: Long,
        rewoundToMs: Long,
        bookId: String,
        instanceId: String?,
        firedAtMs: Long = nowMs(),
    ) {
        require(rewoundFromMs >= 0 && rewoundToMs >= 0) { "Positions must be non-negative" }
        dataStore.edit { prefs ->
            prefs[REWOUND_FROM] = rewoundFromMs
            prefs[REWOUND_TO] = rewoundToMs
            prefs[FIRED_AT] = firedAtMs
            prefs[BOOK_ID] = bookId
            if (instanceId == null) prefs.remove(INSTANCE_ID) else prefs[INSTANCE_ID] = instanceId
            prefs[CONSUMED] = false
        }
    }

    suspend fun peekSleepRewindUndo(bookId: String, instanceId: String?): SleepRewindUndo? =
        dataStore.data.first().decode()?.takeIf {
            !it.consumed && it.bookId == bookId && it.instanceId == instanceId
        }

    /** Claims and returns the pre-rewind place once; rejected claims change nothing. */
    suspend fun takeSleepRewindUndo(
        bookId: String,
        instanceId: String?,
        currentPositionMs: Long,
    ): SleepRewindUndo? {
        var claimed: SleepRewindUndo? = null
        val now = nowMs()
        dataStore.edit { prefs ->
            val undo = prefs.decode() ?: return@edit
            val ageMs = if (now >= undo.firedAtMs) now - undo.firedAtMs else Long.MAX_VALUE
            val distanceMs = if (currentPositionMs >= undo.rewoundToMs) {
                currentPositionMs - undo.rewoundToMs
            } else {
                undo.rewoundToMs - currentPositionMs
            }
            if (!undo.consumed && undo.bookId == bookId && undo.instanceId == instanceId &&
                ageMs <= SLEEP_REWIND_UNDO_WINDOW_MS && distanceMs <= SLEEP_REWIND_UNDO_TOLERANCE_MS
            ) {
                prefs[CONSUMED] = true
                claimed = undo.copy(consumed = true)
            }
        }
        return claimed
    }

    private fun Preferences.decode(): SleepRewindUndo? {
        val from = this[REWOUND_FROM] ?: return null
        val to = this[REWOUND_TO] ?: return null
        val firedAt = this[FIRED_AT] ?: return null
        val book = this[BOOK_ID] ?: return null
        val consumed = this[CONSUMED] ?: return null
        if (from < 0 || to < 0) return null
        return SleepRewindUndo(from, to, firedAt, book, this[INSTANCE_ID], consumed)
    }

    private companion object {
        val REWOUND_FROM = longPreferencesKey("sleep_rewind_undo_rewoundFromMs")
        val REWOUND_TO = longPreferencesKey("sleep_rewind_undo_rewoundToMs")
        val FIRED_AT = longPreferencesKey("sleep_rewind_undo_firedAtMs")
        val BOOK_ID = stringPreferencesKey("sleep_rewind_undo_bookId")
        val INSTANCE_ID = stringPreferencesKey("sleep_rewind_undo_instanceId")
        val CONSUMED = booleanPreferencesKey("sleep_rewind_undo_consumed")
    }
}
