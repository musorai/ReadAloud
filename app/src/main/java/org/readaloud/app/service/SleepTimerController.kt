// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import java.time.LocalDateTime
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Auto-window defaults are preferences, separate from the active timer. */
data class AutoSleepSettings(
    val enabled: Boolean = false,
    val startMinutes: Int = 22 * 60,
    val endMinutes: Int = 6 * 60,
)

interface DismissedWindowStore {
    var dismissedWindowStartDate: String?
}

/** Identifies an overnight window by the date on which it started. */
class AutoSleepWindowPolicy(private val store: DismissedWindowStore) {
    fun shouldAutoStart(settings: AutoSleepSettings, now: LocalDateTime): Boolean =
        settings.enabled && insideWindow(settings, now) &&
            store.dismissedWindowStartDate != windowStartDate(settings, now).toString()

    fun dismissTonight(now: LocalDateTime, settings: AutoSleepSettings = AutoSleepSettings()) {
        store.dismissedWindowStartDate = windowStartDate(settings, now).toString()
    }

    fun turnOnAuto() {
        store.dismissedWindowStartDate = null
    }

    private fun insideWindow(settings: AutoSleepSettings, now: LocalDateTime): Boolean {
        val minute = now.hour * 60 + now.minute
        return if (settings.startMinutes <= settings.endMinutes) {
            minute >= settings.startMinutes && minute < settings.endMinutes
        } else {
            minute >= settings.startMinutes || minute < settings.endMinutes
        }
    }

    private fun windowStartDate(settings: AutoSleepSettings, now: LocalDateTime) =
        if (settings.startMinutes > settings.endMinutes &&
            now.hour * 60 + now.minute < settings.endMinutes
        ) {
            now.toLocalDate().minusDays(1)
        } else {
            now.toLocalDate()
        }
}

enum class SleepTimerMode { OFF, TIME, CHAPTER }
enum class ShakeMode { OFF, ADD_TIME, RESET_TIMER }

enum class ShakeSensitivity(val threshold: Float) {
    VERY_HIGH(8f), HIGH(13f), MEDIUM(18f), LOW(23f), VERY_LOW(28f),
}

data class SleepTimerState(
    val mode: SleepTimerMode = SleepTimerMode.OFF,
    val timerGeneration: Long = 0L,
    val initialDurationSec: Long = 0L,
    val remainingSec: Long = 0L,
    val deadlineElapsedMs: Long? = null,
    val targetStopBookMs: Long? = null,
    val fadeStartVolume: Float? = null,
    val shakeMode: ShakeMode = ShakeMode.OFF,
    val isPlaying: Boolean = false,
    val inForeground: Boolean = true,
) {
    val fadeActive: Boolean get() = fadeStartVolume != null
}

/** Effects are executed by PlaybackService adapters; this class never owns a player. */
sealed interface SleepTimerEffect {
    data class SetVolume(val volume: Float) : SleepTimerEffect
    data class RegisterShakeSensor(val sensorType: Int, val samplingPeriodUs: Int) : SleepTimerEffect
    data object UnregisterShakeSensor : SleepTimerEffect
    data object DoubleBuzz : SleepTimerEffect
    data object TimerFired : SleepTimerEffect
}

/**
 * Monotonic D12 timer reducer. Every delayed callback checks its generation, and
 * every exit path restores the captured fade volume without seeking playback.
 */
class SleepTimerController(
    private val scope: CoroutineScope,
    private val elapsedRealtime: () -> Long,
    private val currentPlaybackBookMs: () -> Long = { 0L },
    private val userVolume: () -> Float = { 1f },
    private val audioFocusDuckFactor: () -> Float = { 1f },
    private val onEffect: (SleepTimerEffect) -> Unit,
) {
    private val mutableState = MutableStateFlow(SleepTimerState())
    val state: StateFlow<SleepTimerState> = mutableState.asStateFlow()
    private var timerJob: Job? = null
    private var sensorRegistered = false
    private var lastShakeHandledElapsedMs: Long? = null
    private var originalTargetStopBookMs = 0L
    private var bookDurationMs = Long.MAX_VALUE

    fun startPreset(minutes: Long) {
        if (minutes <= 0L) return
        val duration = if (minutes >= MAX_TIMER_SEC / 60L) MAX_TIMER_SEC else minutes * 60L
        restoreFade()
        val generation = mutableState.value.timerGeneration + 1L
        mutableState.value = mutableState.value.copy(
            mode = SleepTimerMode.TIME,
            timerGeneration = generation,
            initialDurationSec = duration,
            remainingSec = duration,
            deadlineElapsedMs = elapsedRealtime() + duration * 1_000L,
            targetStopBookMs = null,
            fadeStartVolume = null,
        )
        syncSensor()
        launchLoop(generation)
    }

    fun startEndOfChapter(
        currentPlaybackBookMs: Long,
        chapterEndBookMs: Long,
        nextChapterEndBookMs: Long?,
        bookDurationMs: Long,
    ) {
        restoreFade()
        this.bookDurationMs = bookDurationMs.coerceAtLeast(0L)
        val selected = if (chapterEndBookMs - currentPlaybackBookMs < 60_000L &&
            nextChapterEndBookMs != null
        ) nextChapterEndBookMs else chapterEndBookMs
        originalTargetStopBookMs = selected.coerceIn(0L, this.bookDurationMs)
        val generation = mutableState.value.timerGeneration + 1L
        mutableState.value = mutableState.value.copy(
            mode = SleepTimerMode.CHAPTER,
            timerGeneration = generation,
            initialDurationSec = ((originalTargetStopBookMs - currentPlaybackBookMs) / 1_000L)
                .coerceIn(0L, MAX_TIMER_SEC),
            remainingSec = ((originalTargetStopBookMs - currentPlaybackBookMs) / 1_000L)
                .coerceIn(0L, MAX_TIMER_SEC),
            deadlineElapsedMs = null,
            targetStopBookMs = originalTargetStopBookMs,
            fadeStartVolume = null,
        )
        syncSensor()
        launchLoop(generation)
    }

    fun addTime(seconds: Long = SHAKE_ADD_SECONDS) {
        val current = mutableState.value
        if (current.mode == SleepTimerMode.OFF || seconds <= 0L) return
        restoreFade()
        val initial = addCapped(current.initialDurationSec, seconds)
        when (current.mode) {
            SleepTimerMode.TIME -> {
                val remaining = addCapped(current.remainingSec, seconds)
                mutableState.value = current.copy(
                    initialDurationSec = initial,
                    remainingSec = remaining,
                    deadlineElapsedMs = elapsedRealtime() + remaining * 1_000L,
                    fadeStartVolume = null,
                )
            }
            SleepTimerMode.CHAPTER -> {
                val increment = if (seconds > Long.MAX_VALUE / 1_000L) Long.MAX_VALUE else seconds * 1_000L
                val oldTarget = current.targetStopBookMs ?: return
                val expanded = if (increment > Long.MAX_VALUE - oldTarget) Long.MAX_VALUE else oldTarget + increment
                val target = expanded.coerceAtMost(bookDurationMs)
                mutableState.value = current.copy(
                    initialDurationSec = initial,
                    remainingSec = chapterRemaining(target),
                    targetStopBookMs = target,
                    fadeStartVolume = null,
                )
            }
            SleepTimerMode.OFF -> Unit
        }
    }

    fun resetTimer() {
        val current = mutableState.value
        if (current.mode == SleepTimerMode.OFF) return
        restoreFade()
        val generation = current.timerGeneration + 1L
        val now = elapsedRealtime()
        mutableState.value = when (current.mode) {
            SleepTimerMode.TIME -> current.copy(
                timerGeneration = generation,
                remainingSec = current.initialDurationSec,
                deadlineElapsedMs = now + current.initialDurationSec * 1_000L,
                fadeStartVolume = null,
            )
            SleepTimerMode.CHAPTER -> {
                val target = maxOf(originalTargetStopBookMs, currentPlaybackBookMs())
                    .coerceAtMost(bookDurationMs)
                current.copy(
                    timerGeneration = generation,
                    remainingSec = chapterRemaining(target),
                    targetStopBookMs = target,
                    fadeStartVolume = null,
                )
            }
            SleepTimerMode.OFF -> return
        }
        syncSensor()
        launchLoop(generation)
    }

    fun cancelTimer() {
        restoreFade()
        val generation = mutableState.value.timerGeneration + 1L
        mutableState.value = mutableState.value.copy(
            mode = SleepTimerMode.OFF,
            timerGeneration = generation,
            remainingSec = 0L,
            deadlineElapsedMs = null,
            targetStopBookMs = null,
            fadeStartVolume = null,
        )
        timerJob?.cancel()
        timerJob = null
        syncSensor()
    }

    fun onPlaybackChanged(isPlaying: Boolean, inForeground: Boolean = mutableState.value.inForeground) {
        mutableState.value = mutableState.value.copy(isPlaying = isPlaying, inForeground = inForeground)
        syncSensor()
    }

    fun setShakeMode(mode: ShakeMode) {
        mutableState.value = mutableState.value.copy(shakeMode = mode)
        syncSensor()
    }

    fun onShake(x: Float, y: Float, z: Float, sensitivity: ShakeSensitivity = ShakeSensitivity.MEDIUM) {
        val current = mutableState.value
        if (current.mode == SleepTimerMode.OFF || !current.isPlaying || current.shakeMode == ShakeMode.OFF) return
        val now = elapsedRealtime()
        val previous = lastShakeHandledElapsedMs
        if (previous != null && now - previous < SHAKE_COOLDOWN_MS) return
        if (sqrt(x * x + y * y + z * z) <= sensitivity.threshold) return
        lastShakeHandledElapsedMs = now
        when (current.shakeMode) {
            ShakeMode.ADD_TIME -> addTime()
            ShakeMode.RESET_TIMER -> resetTimer()
            ShakeMode.OFF -> return
        }
        onEffect(SleepTimerEffect.DoubleBuzz)
    }

    fun recoverInterruptedFade(volumeBeforeFade: Float) {
        onEffect(SleepTimerEffect.SetVolume(volumeBeforeFade))
    }

    fun destroy() = cancelTimer()

    private fun launchLoop(generation: Long) {
        timerJob?.cancel()
        timerJob = scope.launch {
            try {
                while (isActive && mutableState.value.timerGeneration == generation) {
                    val current = mutableState.value
                    delay(tickIntervalMs(current.inForeground, current.fadeActive))
                    if (mutableState.value.timerGeneration != generation) break
                    tick(generation)
                }
            } finally {
                restoreFade()
            }
        }
    }

    private fun tick(generation: Long) {
        val current = mutableState.value
        if (current.timerGeneration != generation || current.mode == SleepTimerMode.OFF) return
        val remaining = when (current.mode) {
            SleepTimerMode.TIME -> {
                val deadline = current.deadlineElapsedMs ?: return
                if (elapsedRealtime() >= deadline) return fire()
                ((deadline - elapsedRealtime() + 999L) / 1_000L).coerceAtLeast(1L)
            }
            SleepTimerMode.CHAPTER -> {
                val target = current.targetStopBookMs ?: return
                if (currentPlaybackBookMs() >= (target - CHAPTER_END_GUARD_MS).coerceAtLeast(0L)) return fire()
                chapterRemaining(target)
            }
            SleepTimerMode.OFF -> return
        }
        val fadeStart = if (remaining <= FADE_DURATION_SEC) {
            current.fadeStartVolume ?: (userVolume() * audioFocusDuckFactor())
        } else null
        mutableState.value = current.copy(remainingSec = remaining, fadeStartVolume = fadeStart)
        if (fadeStart != null) {
            onEffect(SleepTimerEffect.SetVolume(fadeStart * remaining.toFloat() / FADE_DURATION_SEC))
        }
    }

    private fun fire() {
        try {
            mutableState.value = mutableState.value.copy(
                mode = SleepTimerMode.OFF,
                timerGeneration = mutableState.value.timerGeneration + 1L,
                remainingSec = 0L,
                deadlineElapsedMs = null,
                targetStopBookMs = null,
            )
            syncSensor()
            onEffect(SleepTimerEffect.TimerFired)
        } finally {
            restoreFade()
        }
    }

    private fun restoreFade() {
        val volume = mutableState.value.fadeStartVolume ?: return
        mutableState.value = mutableState.value.copy(fadeStartVolume = null)
        onEffect(SleepTimerEffect.SetVolume(volume))
    }

    private fun chapterRemaining(target: Long): Long =
        ((target - currentPlaybackBookMs() + 999L) / 1_000L).coerceIn(0L, MAX_TIMER_SEC)

    private fun syncSensor() {
        val current = mutableState.value
        val needed = current.mode != SleepTimerMode.OFF && current.isPlaying && current.shakeMode != ShakeMode.OFF
        if (needed == sensorRegistered) return
        sensorRegistered = needed
        onEffect(
            if (needed) SleepTimerEffect.RegisterShakeSensor(SHAKE_SENSOR_TYPE, SHAKE_SAMPLING_PERIOD_US)
            else SleepTimerEffect.UnregisterShakeSensor,
        )
    }

    private fun addCapped(first: Long, second: Long): Long =
        if (first >= MAX_TIMER_SEC || second >= MAX_TIMER_SEC - first) MAX_TIMER_SEC else first + second

    companion object {
        const val MAX_TIMER_SEC = 12L * 60L * 60L
        const val SHAKE_ADD_SECONDS = 300L
        const val SHAKE_SENSOR_TYPE = 10 // android.hardware.Sensor.TYPE_LINEAR_ACCELERATION
        const val SHAKE_SAMPLING_PERIOD_US = 100_000
        private const val FADE_DURATION_SEC = 30L
        private const val CHAPTER_END_GUARD_MS = 2_500L
        private const val SHAKE_COOLDOWN_MS = 3_000L

        internal fun tickIntervalMs(foreground: Boolean, fading: Boolean): Long =
            if (foreground || fading) 1_000L else 5_000L
    }
}
