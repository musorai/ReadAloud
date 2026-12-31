// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

/** Freezes paused positions and quarantines decoder failures until a current rebuild completes. */
class PausedDecoderGuard {
    var frozenPausedPositionMs: Long? = null
        private set
    var pausedBookTimelineMs: Long? = null
        private set
    var quarantined: Boolean = false
        private set
    var rebuildGeneration: Long = 0L
        private set

    fun onPause(positionMs: Long, bookTimelineMs: Long) {
        freeze(positionMs, bookTimelineMs)
    }

    fun onPausedSeek(positionMs: Long, bookTimelineMs: Long) {
        freeze(positionMs, bookTimelineMs)
    }

    /** Returns true when a paused decoder failure outside natural-end grace is quarantined. */
    fun onDecoderError(
        isPlaying: Boolean,
        reportedPositionMs: Long,
        reportedDurationMs: Long?,
    ): Boolean {
        if (isPlaying || isWithinNaturalEndGrace(reportedPositionMs, reportedDurationMs)) return false
        quarantined = true
        rebuildGeneration += 1
        return true
    }

    fun shouldIgnoreTransition(): Boolean = quarantined

    fun canPlay(): Boolean = !quarantined

    /** A stale rebuild can never reopen playback after a newer decoder failure. */
    fun onRebuilt(generation: Long): Boolean {
        if (generation != rebuildGeneration) return false
        quarantined = false
        return true
    }

    private fun freeze(positionMs: Long, bookTimelineMs: Long) {
        frozenPausedPositionMs = positionMs
        pausedBookTimelineMs = bookTimelineMs
    }

    private fun isWithinNaturalEndGrace(positionMs: Long, durationMs: Long?): Boolean =
        durationMs != null && positionMs >= (durationMs - NATURAL_END_GRACE_MS).coerceAtLeast(0L)

    private companion object {
        const val NATURAL_END_GRACE_MS = 2_000L
    }
}
