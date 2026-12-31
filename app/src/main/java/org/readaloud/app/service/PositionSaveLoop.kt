// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The periodic position-save loop of `PlaybackService`, owned idempotently
 * and kept ALIVE across preview transitions (report L76, L382 item 1, L4911).
 *
 * Previously `playPreview` cancelled `positionSaveJob` and nulled it, so after
 * playing one libro.fm sample the service never saved positions periodically
 * and never ran its recovery-gate tick again for the rest of the process.
 *
 * Semantics:
 * - The loop runs until [cancel] (service `onDestroy`) or external job
 *   cancellation; it is NEVER stopped on preview entry/exit.
 * - While [isPreviewNow] is true, a tick SKIPS both [onCheckRecovery] and
 *   [onSavePosition]: zero preview positions are written and preview playback
 *   cannot reset the error-recovery gate.
 * - While a real book is current, ticks run [onCheckRecovery] then
 *   [onSavePosition] every [intervalMs].
 * - [ensureStarted] is thread-safe and idempotent: repeated calls while the
 *   loop is active never start a second loop; if the underlying [job] was
 *   cancelled externally (e.g. `job?.cancel()`), the next [ensureStarted]
 *   starts a fresh loop cleanly.
 */
internal class PositionSaveLoop(
    private val scope: CoroutineScope,
    private val intervalMs: Long,
    private val isPreviewNow: () -> Boolean,
    private val onCheckRecovery: suspend () -> Unit,
    private val onSavePosition: suspend () -> Unit,
) {
    private val lock = Any()

    @Volatile
    private var loopJob: Job? = null

    /** The current underlying coroutine [Job] (null before first start / after [cancel]). */
    internal val job: Job?
        get() = loopJob

    val isActive: Boolean
        get() = loopJob?.isActive == true

    /** How many loop coroutines this runner has launched (1 after N ensureStarted calls). */
    internal var startCount: Int = 0
        private set

    fun ensureStarted() {
        synchronized(lock) {
            if (loopJob?.isActive == true) return
            startCount += 1
            loopJob = scope.launch {
                while (isActive) {
                    delay(intervalMs)
                    if (!isActive) break
                    if (isPreviewNow()) continue
                    onCheckRecovery()
                    if (!isActive) break
                    onSavePosition()
                }
            }
        }
    }

    fun cancel() {
        synchronized(lock) {
            loopJob?.cancel()
            loopJob = null
        }
    }
}
