// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `markAsFinishedTimeRemaining` (<10 s) deferral policy of [AbsProgressReporter]:
 * on ABS a PATCH with `duration > 0` and `duration - currentTime < 10` s
 * remaining (including negative remaining) sets `isFinished = true`.
 */
class AbsProgressPushPolicyTest {

    @Test
    fun defersInsideTheTenSecondRemainingWindow() {
        assertTrue(shouldDeferAbsAudioPush(bookAbsoluteMs = 90_001L, bookDurationMs = 100_000L)) // 9.999 s left
        assertTrue(shouldDeferAbsAudioPush(bookAbsoluteMs = 99_999L, bookDurationMs = 100_000L))
    }

    @Test
    fun defersWhenPositionPassesTheDurationNegativeRemaining() {
        assertTrue(shouldDeferAbsAudioPush(bookAbsoluteMs = 100_000L, bookDurationMs = 100_000L)) // 0 s left
        assertTrue(shouldDeferAbsAudioPush(bookAbsoluteMs = 130_000L, bookDurationMs = 100_000L)) // -30 s
    }

    @Test
    fun doesNotDeferAtExactlyTenSecondsOrEarlier() {
        assertFalse(shouldDeferAbsAudioPush(bookAbsoluteMs = 90_000L, bookDurationMs = 100_000L)) // exactly 10 s left
        assertFalse(shouldDeferAbsAudioPush(bookAbsoluteMs = 4_000L, bookDurationMs = 24_000L))
        assertFalse(shouldDeferAbsAudioPush(bookAbsoluteMs = 0L, bookDurationMs = 100_000L))
    }

    @Test
    fun neverDefersWhenDurationIsUnknownOrNonPositive() {
        assertFalse(shouldDeferAbsAudioPush(bookAbsoluteMs = 5_000L, bookDurationMs = null))
        assertFalse(shouldDeferAbsAudioPush(bookAbsoluteMs = 5_000L, bookDurationMs = 0L))
        assertFalse(shouldDeferAbsAudioPush(bookAbsoluteMs = 5_000L, bookDurationMs = -1_000L))
    }
}
