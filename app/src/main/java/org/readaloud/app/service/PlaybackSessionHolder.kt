// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.readaloud.app.domain.model.BookSource
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The book the playback SESSION holds (continue-listing removal design 4.5
 * bullet 3 / 4.3): set when the queue is successfully built in
 * [PlaybackService.loadAndPlay], cleared on stop/destroy. Null = no live
 * session.
 *
 * Two consumers:
 * - the mini-player's live identity: while a session is live it shows the
 *   session's book regardless of removal state; the position table's
 *   most-recent row would flip to the second book the moment the session's
 *   book is removed, so the session identity comes from HERE, not the table;
 * - the trash's permanent-deletion block: the loaded session's book -
 *   playing, paused or ended - cannot be purged until the session stops,
 *   because a resume, a replay after natural end or a destroy re-save would
 *   resurrect a purged row.
 *
 * Lifecycle note: a killed service stops saving, so a stale holder cannot
 * resurrect anything; the preservation upsert (R0) covers plain removal.
 */
@Singleton
class PlaybackSessionHolder @Inject constructor() {

    data class SessionBook(val bookId: String, val source: BookSource)

    private val _current = MutableStateFlow<SessionBook?>(null)
    val current: StateFlow<SessionBook?> = _current.asStateFlow()

    /** Live timer state is session state, never a persisted Settings default. */
    private val _sleepTimer = MutableStateFlow(SleepTimerState())
    val sleepTimer: StateFlow<SleepTimerState> = _sleepTimer.asStateFlow()

    data class SleepRewindNotice(
        val bookId: String,
        val source: BookSource,
        val rewindSeconds: Int,
        val firedAtMs: Long,
    )

    private val _sleepRewindNotice = MutableStateFlow<SleepRewindNotice?>(null)
    val sleepRewindNotice: StateFlow<SleepRewindNotice?> = _sleepRewindNotice.asStateFlow()

    fun updateSleepTimer(state: SleepTimerState) {
        _sleepTimer.value = state
    }

    fun showSleepRewind(bookId: String, source: BookSource, rewindSeconds: Int, firedAtMs: Long) {
        _sleepRewindNotice.value = SleepRewindNotice(bookId, source, rewindSeconds, firedAtMs)
    }

    fun clearSleepRewindNotice() {
        _sleepRewindNotice.value = null
    }

    /** Called by PlaybackService when a queue is successfully set up. */
    fun set(bookId: String, source: BookSource) {
        _current.value = SessionBook(bookId, source)
    }

    /** Called on ACTION_STOP and onDestroy. */
    fun clear() {
        _current.value = null
        _sleepTimer.value = SleepTimerState()
        _sleepRewindNotice.value = null
    }
}