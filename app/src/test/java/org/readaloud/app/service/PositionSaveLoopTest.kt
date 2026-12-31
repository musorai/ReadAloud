// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Virtual-time JVM tests for [PositionSaveLoop] (report L76, L382 item 1, L4911).
 * Pure coroutines + JUnit4 — no Android Looper/Robolectric.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PositionSaveLoopTest {

    private class FakePlaybackWorld {
        var previewNow: Boolean = false
        var currentKey: String = "bookA"
        var playerPositionMs: Long = 1_000L
        var previewPlayerPositionMs: Long = 7_777L

        val store = mutableMapOf<String, Long>()
        val saveKeys = mutableListOf<String>()
        var saveTicks = 0
        var recoveryTicks = 0
        var activeCallbacks = 0
        var maxConcurrentCallbacks = 0
    }

    private fun kotlinx.coroutines.test.TestScope.harness(
        world: FakePlaybackWorld,
        intervalMs: Long = 5_000L,
    ): PositionSaveLoop {
        fun trackCallback(block: () -> Unit) {
            world.activeCallbacks += 1
            world.maxConcurrentCallbacks = maxOf(world.maxConcurrentCallbacks, world.activeCallbacks)
            try {
                block()
            } finally {
                world.activeCallbacks -= 1
            }
        }
        return PositionSaveLoop(
            scope = backgroundScope,
            intervalMs = intervalMs,
            isPreviewNow = { world.previewNow },
            onCheckRecovery = {
                trackCallback { world.recoveryTicks += 1 }
            },
            onSavePosition = {
                trackCallback {
                    world.saveTicks += 1
                    world.saveKeys += world.currentKey
                    val pos = if (world.previewNow) world.previewPlayerPositionMs else world.playerPositionMs
                    world.store[world.currentKey] = pos
                }
            },
        )
    }

    @Test
    fun bookPreviewBookCycleSkipsPreviewTicksAndKeepsExactlyOneLoopAlive() = runTest {
        val world = FakePlaybackWorld()
        val loop = harness(world)
        loop.ensureStarted()
        runCurrent()

        // 1. Book A active: 10 s -> exactly 2 position saves and 2 recovery checks.
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(2, world.saveTicks)
        assertEquals(2, world.recoveryTicks)
        assertEquals(listOf("bookA", "bookA"), world.saveKeys)
        val bookAStoredAtPreviewStart = world.store["bookA"]
        assertEquals(1_000L, bookAStoredAtPreviewStart)

        // 2. Switch to preview (10 s duration, tagged preview): advance clock ->
        // 0 additional saves, 0 recovery checks, no preview write, book A row unchanged.
        world.previewNow = true
        world.currentKey = "preview"
        // Calling ensureStarted on preview start (as PlaybackService does) is a no-op.
        loop.ensureStarted()
        loop.ensureStarted()
        runCurrent()
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals("no position saves during preview", 2, world.saveTicks)
        assertEquals("no recovery checks during preview", 2, world.recoveryTicks)
        assertFalse("preview position must never be stored", world.store.containsKey("preview"))
        assertFalse("preview's position never leaks into any stored row", world.store.containsValue(7_777L))
        assertEquals("book A's stored position is unchanged during preview", bookAStoredAtPreviewStart, world.store["bookA"])
        assertEquals(1, loop.startCount)
        assertTrue(loop.isActive)

        // 3. Return to real book A: repeated ensureStarted() calls stay idempotent and
        // position saves AND recovery checks resume on the SAME single loop.
        world.previewNow = false
        world.currentKey = "bookA"
        world.playerPositionMs = 12_500L
        repeat(5) { loop.ensureStarted() }
        runCurrent()
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals("saves resume after preview", 4, world.saveTicks)
        assertEquals("recovery checks resume after preview", 4, world.recoveryTicks)
        assertEquals(12_500L, world.store["bookA"])
        assertEquals(1, loop.startCount)
        assertEquals(1, world.maxConcurrentCallbacks)
        assertEquals(0, world.activeCallbacks)
        assertTrue(loop.isActive)

        // 4. onDestroy / loop cancel stops ticks for good.
        loop.cancel()
        assertFalse(loop.isActive)
        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(4, world.saveTicks)
        assertEquals(4, world.recoveryTicks)
    }

    @Test
    fun repeatedEnsureStartedWhileActiveNeverCreatesASecondLoop() = runTest {
        val world = FakePlaybackWorld()
        val loop = harness(world)
        repeat(10) {
            loop.ensureStarted()
            runCurrent()
        }
        assertEquals(1, loop.startCount)
        assertEquals(0, world.saveTicks) // first tick fires after one full interval
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, world.saveTicks)
        assertEquals(1, world.recoveryTicks)
        assertEquals(1, world.maxConcurrentCallbacks)
        assertEquals(1, loop.startCount)
        loop.cancel()
    }

    @Test
    fun ensureStartedRestartsCleanlyAfterExternalJobCancellation() = runTest {
        val world = FakePlaybackWorld()
        val loop = harness(world)
        loop.ensureStarted()
        runCurrent()
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, world.saveTicks)
        assertEquals(1, loop.startCount)

        // Simulate an external actor cancelling positionSaveJob directly (the old
        // playPreview bug did `positionSaveJob?.cancel()` without our loop knowing).
        loop.job?.cancel()
        runCurrent()
        assertFalse(loop.isActive)

        // While cancelled, ticks are dead.
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, world.saveTicks)

        // Idempotent ensureStarted restarts cleanly; subsequent ensureStarted calls
        // do not add more loops.
        loop.ensureStarted()
        loop.ensureStarted()
        runCurrent()
        assertTrue(loop.isActive)
        assertEquals(2, loop.startCount)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(3, world.saveTicks)
        assertEquals(3, world.recoveryTicks)
        assertEquals(1, world.maxConcurrentCallbacks)
        assertEquals(0, world.activeCallbacks)
        loop.cancel()
    }
}
