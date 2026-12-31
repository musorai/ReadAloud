// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import android.os.SystemClock

/** Monotonic, media-time auto-rewind; playback speed deliberately has no effect. */
class SmartAutoRewind(
    private val elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime,
    private val activationDelayMs: Long = 0L,
) {
    private var pausedAtMs: Long? = null
    private var seekedWhilePaused = false

    init {
        require(activationDelayMs >= 0) { "Activation delay must be non-negative" }
    }

    fun onPause() {
        if (pausedAtMs == null) pausedAtMs = elapsedRealtimeMs()
    }

    fun onSeekWhilePaused() {
        if (pausedAtMs != null) seekedWhilePaused = true
    }

    /** Returns the clamped resume target, or null when a paused seek owns the position. */
    fun resumePosition(
        currentPositionMs: Long,
        chapterStartMs: Long = 0L,
        playbackSpeed: Float = 1.0f,
    ): Long? {
        val startedAt = pausedAtMs ?: return null
        pausedAtMs = null
        val skip = seekedWhilePaused
        seekedWhilePaused = false
        if (skip) return null

        val pausedMs = (elapsedRealtimeMs() - startedAt).coerceAtLeast(0L)
        if (pausedMs < activationDelayMs) return null
        val rewindMs = 1_000L +
            pausedMs.coerceAtMost(MAX_PAUSE_MS) * MAX_EXTRA_REWIND_MS / MAX_PAUSE_MS
        val floor = chapterStartMs.coerceAtLeast(0L)
        return (currentPositionMs - rewindMs).coerceAtLeast(floor)
    }

    private companion object {
        const val MAX_PAUSE_MS = 3_600_000L
        const val MAX_EXTRA_REWIND_MS = 29_000L
    }
}
