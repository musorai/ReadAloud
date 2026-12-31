// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import java.time.LocalDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerControllerTest {

    private class MemoryDismissalStore : DismissedWindowStore {
        override var dismissedWindowStartDate: String? = null
    }

    private fun TestScope.controller(
        effects: MutableList<SleepTimerEffect>,
        position: () -> Long = { 0L },
        volume: () -> Float = { 1f },
        duck: () -> Float = { 1f },
    ) = SleepTimerController(
        scope = backgroundScope,
        elapsedRealtime = { testScheduler.currentTime },
        currentPlaybackBookMs = position,
        userVolume = volume,
        audioFocusDuckFactor = duck,
        onEffect = effects::add,
    )

    @Test
    fun windowDismissalPersistsAcrossMidnight() {
        val store = MemoryDismissalStore()
        val settings = AutoSleepSettings(enabled = true)
        val policy = AutoSleepWindowPolicy(store)
        val beforeMidnight = LocalDateTime.of(2026, 12, 31, 23, 30)
        val afterMidnight = LocalDateTime.of(2027, 1, 1, 0, 30)

        assertTrue(policy.shouldAutoStart(settings, beforeMidnight))
        policy.dismissTonight(beforeMidnight)
        assertEquals("2026-12-31", store.dismissedWindowStartDate)
        assertFalse(policy.shouldAutoStart(settings, afterMidnight))
        val recreated = AutoSleepWindowPolicy(store)
        assertFalse(recreated.shouldAutoStart(settings, afterMidnight))
        recreated.turnOnAuto()
        assertTrue(recreated.shouldAutoStart(settings, afterMidnight))
        assertTrue(recreated.shouldAutoStart(settings, LocalDateTime.of(2027, 1, 1, 23, 0)))
    }

    @Test
    fun resetAndShakeHaveZeroSeekEffects() = runTest {
        val effects = mutableListOf<SleepTimerEffect>()
        var position = 123_456L
        val controller = controller(effects, { position }, { 0.8f }, { 0.5f })
        assertEquals(ShakeMode.OFF, controller.state.value.shakeMode)
        assertEquals(18f, ShakeSensitivity.MEDIUM.threshold, 0f)
        assertEquals(listOf(8f, 13f, 18f, 23f, 28f), ShakeSensitivity.entries.map { it.threshold })

        controller.startPreset(45)
        controller.onPlaybackChanged(isPlaying = true, inForeground = true)
        controller.setShakeMode(ShakeMode.ADD_TIME)
        controller.addTime(15 * 60)
        advanceTimeBy(3_590_000L)
        runCurrent()
        assertEquals(10L, controller.state.value.remainingSec)
        assertEquals(0.4f * 10f / 30f, (effects.last { it is SleepTimerEffect.SetVolume } as SleepTimerEffect.SetVolume).volume, 0.0001f)

        controller.onShake(19f, 0f, 0f)
        assertEquals(3_900L, controller.state.value.initialDurationSec)
        assertEquals(310L, controller.state.value.remainingSec)
        assertEquals(0.4f, (effects.last { it is SleepTimerEffect.SetVolume } as SleepTimerEffect.SetVolume).volume, 0f)
        assertTrue(effects.last() is SleepTimerEffect.DoubleBuzz)
        controller.onShake(19f, 0f, 0f)
        assertEquals(3_900L, controller.state.value.initialDurationSec)

        advanceTimeBy(3_000L)
        runCurrent()
        controller.setShakeMode(ShakeMode.RESET_TIMER)
        controller.onShake(19f, 0f, 0f)
        assertEquals(3_900L, controller.state.value.remainingSec)
        assertEquals(123_456L, position)
        assertFalse(controller.state.value.fadeActive)
        assertTrue(effects.none { it is SleepTimerEffect.TimerFired })
        controller.onPlaybackChanged(isPlaying = false)
        assertTrue(effects.last() is SleepTimerEffect.UnregisterShakeSensor)
        val effectCount = effects.size
        controller.onShake(19f, 0f, 0f)
        assertEquals(effectCount, effects.size)
        assertEquals(10, SleepTimerController.SHAKE_SENSOR_TYPE)
        assertEquals(100_000, SleepTimerController.SHAKE_SAMPLING_PERIOD_US)
        assertEquals(300L, SleepTimerController.SHAKE_ADD_SECONDS)
    }

    @Test
    fun generationCancelsStaleFireAndRestoresFade() = runTest {
        val effects = mutableListOf<SleepTimerEffect>()
        val controller = controller(effects)
        controller.startPreset(1)
        controller.onPlaybackChanged(isPlaying = true, inForeground = false)
        advanceTimeBy(31_000L)
        runCurrent()
        assertTrue(controller.state.value.fadeActive)
        val generation = controller.state.value.timerGeneration

        controller.cancelTimer()
        assertTrue(controller.state.value.timerGeneration > generation)
        assertEquals(1f, (effects.last { it is SleepTimerEffect.SetVolume } as SleepTimerEffect.SetVolume).volume, 0f)
        val fires = effects.count { it is SleepTimerEffect.TimerFired }
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(fires, effects.count { it is SleepTimerEffect.TimerFired })
        assertEquals(SleepTimerMode.OFF, controller.state.value.mode)

        controller.startPreset(1)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(1, effects.count { it is SleepTimerEffect.TimerFired })
        assertEquals(1f, (effects.last { it is SleepTimerEffect.SetVolume } as SleepTimerEffect.SetVolume).volume, 0f)
        controller.recoverInterruptedFade(0.65f)
        assertEquals(0.65f, (effects.last() as SleepTimerEffect.SetVolume).volume, 0f)
        assertEquals(5_000L, SleepTimerController.tickIntervalMs(foreground = false, fading = false))
        assertEquals(1_000L, SleepTimerController.tickIntervalMs(foreground = true, fading = false))
        assertEquals(1_000L, SleepTimerController.tickIntervalMs(foreground = false, fading = true))
    }

    @Test
    fun chapterGuardsAndTwelveHourCap() = runTest {
        val effects = mutableListOf<SleepTimerEffect>()
        var position = 950_000L
        val chapter = controller(effects, { position })
        chapter.startEndOfChapter(
            currentPlaybackBookMs = position,
            chapterEndBookMs = 1_000_000L,
            nextChapterEndBookMs = 1_300_000L,
            bookDurationMs = 1_400_000L,
        )
        assertEquals(1_300_000L, chapter.state.value.targetStopBookMs)
        chapter.addTime()
        assertEquals(1_400_000L, chapter.state.value.targetStopBookMs)
        position = 1_350_000L
        chapter.resetTimer()
        assertEquals(1_350_000L, chapter.state.value.targetStopBookMs)
        assertEquals(1_350_000L, position)

        val capped = controller(mutableListOf())
        capped.startPreset(Long.MAX_VALUE)
        assertEquals(SleepTimerController.MAX_TIMER_SEC, capped.state.value.initialDurationSec)
        capped.addTime(Long.MAX_VALUE)
        assertEquals(SleepTimerController.MAX_TIMER_SEC, capped.state.value.remainingSec)

        position = 0L
        val guard = controller(effects, { position })
        guard.startEndOfChapter(0L, 100_000L, null, 100_000L)
        advanceTimeBy(1_000L)
        runCurrent()
        position = 97_499L
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(effects.none { it is SleepTimerEffect.TimerFired })
        position = 97_500L
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(1, effects.count { it is SleepTimerEffect.TimerFired })
    }
}
