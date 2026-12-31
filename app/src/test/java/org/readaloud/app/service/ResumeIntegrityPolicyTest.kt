// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumeIntegrityPolicyTest {
    @Test
    fun smartRewindUsesMediaSecondsNotSpeed() {
        var elapsedMs = 10_000L
        fun rewindAfterHalfHour(speed: Float): Long? {
            val policy = SmartAutoRewind(elapsedRealtimeMs = { elapsedMs })
            policy.onPause()
            elapsedMs += 1_800_000L
            return policy.resumePosition(
                currentPositionMs = 600_000L,
                chapterStartMs = 0L,
                playbackSpeed = speed,
            )
        }

        assertEquals(584_500L, rewindAfterHalfHour(0.5f))
        assertEquals(584_500L, rewindAfterHalfHour(2.0f))

        val policy = SmartAutoRewind(elapsedRealtimeMs = { elapsedMs })
        policy.onPause()
        policy.onSeekWhilePaused()
        elapsedMs += 3_600_000L
        assertNull(policy.resumePosition(20_000L, chapterStartMs = 5_000L))

        policy.onPause()
        elapsedMs += 3_600_000L
        assertEquals(5_000L, policy.resumePosition(20_000L, chapterStartMs = 5_000L))
    }

    @Test
    fun decoderErrorFreezesTimelineOutsideNaturalEndGrace() {
        val guard = PausedDecoderGuard()
        guard.onPause(positionMs = 90_000L, bookTimelineMs = 490_000L)
        guard.onPausedSeek(positionMs = 80_000L, bookTimelineMs = 480_000L)

        assertTrue(
            guard.onDecoderError(
                isPlaying = false,
                reportedPositionMs = 0L,
                reportedDurationMs = 100_000L,
            ),
        )
        assertTrue(guard.quarantined)
        assertTrue(guard.shouldIgnoreTransition())
        assertEquals(80_000L, guard.frozenPausedPositionMs)
        assertEquals(480_000L, guard.pausedBookTimelineMs)
        assertFalse(guard.canPlay())

        val requiredGeneration = guard.rebuildGeneration
        assertFalse(guard.onRebuilt(requiredGeneration - 1))
        assertFalse(guard.canPlay())
        assertTrue(guard.onRebuilt(requiredGeneration))
        assertTrue(guard.canPlay())

        val naturalEnd = PausedDecoderGuard()
        naturalEnd.onPause(positionMs = 99_000L, bookTimelineMs = 499_000L)
        assertFalse(
            naturalEnd.onDecoderError(
                isPlaying = false,
                reportedPositionMs = 99_000L,
                reportedDurationMs = 100_000L,
            ),
        )
        assertFalse(naturalEnd.quarantined)
        assertTrue(naturalEnd.canPlay())
    }
}
