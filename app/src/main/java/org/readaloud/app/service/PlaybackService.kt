// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.core.os.bundleOf
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.readaloud.app.MainActivity
import org.readaloud.app.data.remote.abs.AbsClient
import org.readaloud.app.data.remote.abs.AbsQualified
import org.readaloud.app.data.remote.abs.isResumeRequest
import org.readaloud.app.data.remote.abs.isUsableMappedStart
import org.readaloud.app.data.remote.abs.mapBookPositionToChapter
import org.readaloud.app.data.remote.abs.resolveStartIndex
import org.readaloud.app.data.remote.abs.serverResumePositionMs
import org.readaloud.app.data.local.prefs.D12PlaybackSettingsStore
import org.readaloud.app.di.ApplicationScope
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.data.remote.librofm.LibroFmPlayback
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching
import java.io.File
import java.io.IOException
import javax.inject.Inject
import kotlin.math.pow

internal fun playbackSourceFromStored(value: String?): BookSource? =
    value?.let { BookSource.fromStoredOrNull(it) }

/**
 * Media3 playback service (Tasks 3.2/3.3/3.4; review remediation plan F2).
 *
 * - Background playback via MediaSessionService; the manifest declares
 *   foregroundServiceType="mediaPlayback" (mandatory on targetSdk 34+).
 * - Start path (F2.4, H5/S4): the app's own controllers send the custom
 *   PLAY_BOOK/STOP session commands (`PlaybackCommands`), granted per
 *   controller in onConnect ONLY to this app's package; system UI and
 *   Bluetooth keep the default commands. One loadJob serializes loads - a new
 *   request cancels the previous one.
 * - Error policy (F2.3, D7): network-class errors pause and keep the position;
 *   HTTP 401/403/404/410 rebuild the queue once at the same point with fresh
 *   URLs (no restore, no holder re-set); decoder/format errors skip the
 *   chapter, capped; counters reset only when playback progresses again.
 * - Position persistence (F2.5, H3): setMediaItems(items, index, position) in
 *   one call; the outgoing book is saved before a queue switch; exit and STOP
 *   save and then clear the session holder inside one NonCancellable job on
 *   the application scope.
 */
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {

    @Inject lateinit var bookRepository: BookRepository

    @Inject lateinit var playbackRepository: PlaybackRepository

    @Inject lateinit var playbackSessionHolder: PlaybackSessionHolder

    @Inject lateinit var playbackErrorHolder: PlaybackErrorHolder

    @Inject lateinit var settingsRepository: SettingsRepository

    @Inject lateinit var progressReporter: ProgressReporter

    @Inject lateinit var d12Settings: D12PlaybackSettingsStore

    @Inject lateinit var settingsDataStore: DataStore<Preferences>

    @Inject lateinit var positionEditFence: PlaybackPositionEditFence

    @Inject @AbsQualified
    lateinit var absOkHttpClient: OkHttpClient

    @Inject
    lateinit var litresHttpClient: org.readaloud.app.data.remote.litres.LitresHttpClient

    @Inject
    lateinit var youtubeHttpClient: org.readaloud.app.data.remote.youtube.YouTubeHttpClient

    @Inject lateinit var absClient: AbsClient

    @Inject @ApplicationScope lateinit var appScope: CoroutineScope

    @Inject lateinit var absSessionBootstrap: org.readaloud.app.data.remote.abs.AbsSessionBootstrap

    private var mediaSession: MediaSession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var positionSaveLoop: PositionSaveLoop? = null
    private var loadJob: Job? = null
    private var consecutiveErrors = 0

    private lateinit var sleepTimerController: SleepTimerController
    private lateinit var sleepRewindUndoStore: SleepRewindUndoStore
    private var smartAutoRewind = SmartAutoRewind()
    private var pausedDecoderGuard = PausedDecoderGuard()
    private var currentDetails: BookDetails? = null
    private var pausedSnapshot: PositionSnapshot? = null
    private var sleepEditInProgress = false
    private var rebuildingPausedDecoder = false
    private var skipNextSmartRewind = false
    private var fadeRecoveryVolume: Float? = null
    private var shakeSensitivity = ShakeSensitivity.MEDIUM
    @Volatile private var shakeSensorRegistered = false
    private var skipSilenceEnabled = false

    private val shakeSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.values.size >= 3) {
                sleepTimerController.onShake(
                    event.values[0], event.values[1], event.values[2], shakeSensitivity,
                )
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** The current item already had its one error-driven recovery (fresh-URL rebuild). */
    private var retriedCurrentItem = false

    /** The pending transition comes from an error-driven skip: it saves nothing. */
    private var errorSkipInProgress = false

    /**
     * The position playback recovered to after an error-driven recovery
     * (finding 2): counters reset only once the 5s tick sees playback
     * ~10 s PAST this point, or an AUTO chapter transition fires - not at
     * READY, where a CDN that 403s a later range request would loop
     * rebuild -> READY -> 403 forever.
     */
    private var recoveryPositionMs: Long = C.TIME_UNSET

    /** A user PLAY_BOOK is loading (finding 3): the rebuild stands down. */
    @Volatile
    private var userLoadInFlight = false

    /**
     * The error-driven rebuild's job (re-check finding 1): a user request
     * CANCELS it. Alone that is not enough - a fetch already in flight only
     * notices cancellation at its next suspension point - so [loadGeneration]
     * is checked again after the fetch, before anything touches the player.
     */
    private var rebuildJob: Job? = null

    /** Bumped by every user PLAY_BOOK; the rebuild's fetch result is dropped when it moved. */
    @Volatile
    private var loadGeneration = 0

    /** The exit teardown (save + holder clear) has started (finding 11). */
    private var exitStarted = false

    companion object {
        // Keys inside MediaMetadata extras identifying the playing book/chapter
        const val EXTRA_TAG_BOOK_ID = "tag_book_id"
        const val EXTRA_TAG_SOURCE = "tag_source"
        const val EXTRA_TAG_CHAPTER_ID = "tag_chapter_id"
        const val EXTRA_TAG_CHAPTER_START_MS = "tag_chapter_start_ms"
        /** The libro.fm sample marker (design 3): present on preview items only. */
        const val EXTRA_PREVIEW = "tag_preview"
        const val PREVIEW_MEDIA_ID = "librofm-preview"

        /**
         * The most recently created instance (review remediation plan F2.9):
         * the foreign-package policy test reads it to assert the grant rule
         * directly - an instrumented controller always connects as this app's
         * own package, so there is no way to BE a foreign controller in a
         * single-process test. Cleared on destroy.
         */
        @VisibleForTesting
        internal var latestInstance: PlaybackService? = null

        private const val POSITION_SAVE_INTERVAL_MS = 5_000L
        private const val MAX_CONSECUTIVE_ERRORS = 3

        /** F3.7 (review MAJOR-3): the server progress fetch must not delay a resume. */
        private const val PROGRESS_FETCH_TIMEOUT_MS = 2_500L

        /** Playback must run this far past the recovery point before the error state resets (finding 2). */
        private const val RECOVERY_PROGRESS_MS = 10_000L
        private val MIN_PITCH = 2.0.pow(-6.0 / 12.0).toFloat()
        private val MAX_PITCH = 2.0.pow(6.0 / 12.0).toFloat()

        /** HTTP statuses whose URLs are stale rather than the network being down (D7). */
        private val REBUILD_HTTP_CODES = setOf(401, 403, 404, 410)
    }

    override fun onCreate() {
        super.onCreate()
        latestInstance = this

        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    // C.CONTENT_TYPE_SPEECH is the deprecated alias of this
                    // constant (lint WrongConstant and UnsafeOptInUsageError).
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            // M15: keep the device awake for network streaming, not just local files.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // OkHttp-backed data source so Audiobookshelf streams carry the
            // Bearer header; file:// (downloaded chapters) stays on the default
            // file source. The interceptor is host-scoped.
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(this)
                    .setDataSourceFactory(
                        ReadAloudDataSourceFactory(this, absOkHttpClient, litresHttpClient.mediaClient, youtubeHttpClient.mediaClient),
                    ),
            )
            .build()

        val session = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivityIntent())
            .setCallback(sessionCallback)
            .build()

        player.addListener(playerListener)
        mediaSession = session
        initialiseD12(player)
        ensurePositionSavingStarted()
    }

    private fun initialiseD12(player: ExoPlayer) {
        sleepRewindUndoStore = SleepRewindUndoStore(settingsDataStore)
        sleepTimerController = SleepTimerController(
            scope = serviceScope,
            elapsedRealtime = SystemClock::elapsedRealtime,
            currentPlaybackBookMs = ::currentPlaybackBookMs,
            userVolume = { mediaSession?.player?.volume ?: 1f },
            onEffect = ::onSleepTimerEffect,
        )
        serviceScope.launch {
            settingsRepository.settings.collect { settings ->
                shakeSensitivity = catching { ShakeSensitivity.valueOf(settings.shakeSensitivity) }
                    .getOrDefault(ShakeSensitivity.MEDIUM)
                val mode = catching { ShakeMode.valueOf(settings.shakeMode) }.getOrDefault(ShakeMode.OFF)
                sleepTimerController.setShakeMode(mode)
            }
        }
        serviceScope.launch {
            var persistedFade: Float? = null
            sleepTimerController.state.collect { state ->
                playbackSessionHolder.updateSleepTimer(state)
                if (state.fadeStartVolume != persistedFade) {
                    persistedFade = state.fadeStartVolume
                    d12Settings.saveInterruptedFade(state.fadeStartVolume)
                }
            }
        }
        serviceScope.launch {
            d12Settings.interruptedFadeVolume()?.let { volume ->
                player.volume = volume
                d12Settings.saveInterruptedFade(null)
            }
        }
    }

    private fun currentPlaybackBookMs(): Long {
        val player = mediaSession?.player ?: return 0L
        val start = player.currentMediaItem?.mediaMetadata?.extras
            ?.getLong(EXTRA_TAG_CHAPTER_START_MS, 0L) ?: 0L
        return start + player.currentPosition.coerceAtLeast(0L)
    }

    /**
     * True for controllers allowed to send the app's own commands (F2.4): only
     * THIS app's own package. System UI and Bluetooth keep the default session
     * commands (transport controls), which is all they need.
     */
    @VisibleForTesting
    internal fun grantsAppCommands(controllerPackageName: String): Boolean =
        controllerPackageName == packageName

    @OptIn(UnstableApi::class) // the DEFAULT_*_COMMANDS constants are unstable API
    private fun defaultSessionCommands() = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()

    @OptIn(UnstableApi::class)
    private fun defaultPlayerCommands() = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS

    @VisibleForTesting
    internal fun connectionResultFor(
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        // Media3 1.11's `super.onConnect` result carries EMPTY command sets
        // (a deprecated default; the real defaults apply only when the
        // callback is NOT overridden), so the sets are built here explicitly:
        // system UI and Bluetooth keep the DEFAULT commands; this app's own
        // controllers additionally get PLAY_BOOK and STOP (F2.4, A4).
        if (!grantsAppCommands(controller.packageName)) {
            return MediaSession.ConnectionResult.accept(
                defaultSessionCommands().build(),
                defaultPlayerCommands(),
            )
        }
        return MediaSession.ConnectionResult.accept(
            defaultSessionCommands()
                .add(PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_PLAY_BOOK))
                .add(PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_STOP))
                .add(PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_PLAY_PREVIEW))
                .add(PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_START_SLEEP_TIMER))
                .add(PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_START_CHAPTER_SLEEP_TIMER))
                .add(PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_CANCEL_SLEEP_TIMER))
                .add(PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_SET_SHAKE_MODE))
                .add(PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_UNDO_SLEEP_REWIND))
                .add(PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_SET_PITCH))
                .add(PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_SET_SKIP_SILENCE))
                .build(),
            defaultPlayerCommands(),
        )
    }

    private val sessionCallback = object : MediaSession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult = connectionResultFor(controller)

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            // Defense in depth: onConnect already granted the commands only to
            // this app's own controllers; check again at the command itself.
            if (!grantsAppCommands(controller.packageName)) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            when (customCommand.customAction) {
                PlaybackCommands.COMMAND_PLAY_BOOK -> {
                    val bookId = args.getString(PlaybackCommands.ARG_BOOK_ID)
                    val sourceName = args.getString(PlaybackCommands.ARG_SOURCE)
                    val source = playbackSourceFromStored(sourceName)
                    if (bookId != null && source != null) {
                        loadAndPlay(
                            bookId = bookId,
                            source = source,
                            chapterId = args.getString(PlaybackCommands.ARG_CHAPTER_ID)
                                ?.takeIf { it.isNotBlank() },
                            startPositionMs = args.getLong(PlaybackCommands.ARG_POSITION_MS, -1L),
                            playWhenReady = args.getBoolean(PlaybackCommands.ARG_PLAY_WHEN_READY, true),
                        )
                    }
                }

                PlaybackCommands.COMMAND_PLAY_PREVIEW -> {
                    val url = args.getString(PlaybackCommands.ARG_PREVIEW_URL)
                    if (!url.isNullOrBlank()) {
                        playPreview(
                            title = args.getString(PlaybackCommands.ARG_PREVIEW_TITLE).orEmpty(),
                            author = args.getString(PlaybackCommands.ARG_PREVIEW_AUTHOR).orEmpty(),
                            url = url,
                            artworkUrl = args.getString(PlaybackCommands.ARG_PREVIEW_ARTWORK),
                            mediaId = args.getString(PlaybackCommands.ARG_PREVIEW_MEDIA_ID)
                                ?: PREVIEW_MEDIA_ID,
                            label = args.getString(PlaybackCommands.ARG_PREVIEW_LABEL)
                                ?: "Sample",
                        )
                    }
                }

                PlaybackCommands.COMMAND_STOP -> stopPlayback()
                PlaybackCommands.COMMAND_START_SLEEP_TIMER ->
                    sleepTimerController.startPreset(args.getLong(PlaybackCommands.ARG_MINUTES, 0L))
                PlaybackCommands.COMMAND_START_CHAPTER_SLEEP_TIMER -> startChapterSleepTimer()
                PlaybackCommands.COMMAND_CANCEL_SLEEP_TIMER -> sleepTimerController.cancelTimer()
                PlaybackCommands.COMMAND_SET_SHAKE_MODE -> {
                    val mode = args.getString(PlaybackCommands.ARG_SHAKE_MODE)
                        ?.let { catching { ShakeMode.valueOf(it) }.getOrNull() } ?: ShakeMode.OFF
                    sleepTimerController.setShakeMode(mode)
                    serviceScope.launch { d12Settings.setShakeMode(mode.name) }
                }
                PlaybackCommands.COMMAND_UNDO_SLEEP_REWIND -> undoSleepRewind()
                PlaybackCommands.COMMAND_SET_PITCH -> setPitch(
                    args.getInt(PlaybackCommands.ARG_PITCH_SEMITONES, 0),
                )
                PlaybackCommands.COMMAND_SET_SKIP_SILENCE -> setSkipSilence(
                    args.getBoolean(PlaybackCommands.ARG_ENABLED, false),
                )
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    private fun startChapterSleepTimer() {
        val player = mediaSession?.player ?: return
        val details = currentDetails ?: return
        val chapterId = player.currentMediaItem?.mediaId ?: return
        val chapters = details.chapters.sortedBy { it.position }
        val index = chapters.indexOfFirst { it.id == chapterId }.takeIf { it >= 0 } ?: return
        fun end(chapter: Chapter): Long? = chapter.durationMs?.let { chapter.startOffsetMs + it }
        val chapterEnd = end(chapters[index]) ?: return
        val bookDuration = chapters.mapNotNull(::end).maxOrNull() ?: return
        sleepTimerController.startEndOfChapter(
            currentPlaybackBookMs = currentPlaybackBookMs(),
            chapterEndBookMs = chapterEnd,
            nextChapterEndBookMs = chapters.getOrNull(index + 1)?.let(::end),
            bookDurationMs = bookDuration,
        )
    }

    private fun setPitch(semitones: Int) {
        val player = mediaSession?.player ?: return
        val clamped = semitones.coerceIn(-6, 6)
        val pitch = 2.0.pow(clamped / 12.0).toFloat()
        player.setPlaybackParameters(PlaybackParameters(player.playbackParameters.speed, pitch))
        currentIdentity()?.let { (bookId, source) ->
            serviceScope.launch { d12Settings.setPitchForBook("${source.name}:$bookId", clamped) }
        }
    }

    @OptIn(UnstableApi::class)
    private fun setSkipSilence(enabled: Boolean) {
        val player = mediaSession?.player as? ExoPlayer ?: return
        player.skipSilenceEnabled = enabled
        skipSilenceEnabled = enabled
        serviceScope.launch { d12Settings.setSkipSilence(enabled) }
    }

    private fun onSleepTimerEffect(effect: SleepTimerEffect) {
        when (effect) {
            is SleepTimerEffect.SetVolume -> {
                val fadeStart = sleepTimerController.state.value.fadeStartVolume
                if (fadeStart != null && fadeRecoveryVolume == null) fadeRecoveryVolume = fadeStart
                mediaSession?.player?.volume = effect.volume.coerceIn(0f, 1f)
                if (fadeStart == null && fadeRecoveryVolume == effect.volume) fadeRecoveryVolume = null
            }
            is SleepTimerEffect.RegisterShakeSensor -> registerShakeSensor(effect)
            SleepTimerEffect.UnregisterShakeSensor -> unregisterShakeSensor()
            SleepTimerEffect.DoubleBuzz -> doubleBuzz()
            SleepTimerEffect.TimerFired -> onSleepTimerFired()
        }
    }

    private fun registerShakeSensor(effect: SleepTimerEffect.RegisterShakeSensor) {
        if (shakeSensorRegistered) return
        val manager = getSystemService(SensorManager::class.java) ?: return
        val sensor = manager.getDefaultSensor(effect.sensorType) ?: return
        shakeSensorRegistered = manager.registerListener(
            shakeSensorListener, sensor, effect.samplingPeriodUs,
        )
    }

    private fun unregisterShakeSensor() {
        getSystemService(SensorManager::class.java)?.unregisterListener(shakeSensorListener)
        shakeSensorRegistered = false
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission") // guarded explicitly above the vibrator calls
    private fun doubleBuzz() {
        // VIBRATE is not declared by the existing manifest. Never turn the shake
        // effect into a crash (or a speaker/screen substitute) when it is unavailable.
        if (checkSelfPermission(Manifest.permission.VIBRATE) != PackageManager.PERMISSION_GRANTED) return
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 80, 80, 80), -1)
        if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator?.vibrate(effect)
        } else {
            getSystemService(Vibrator::class.java)?.vibrate(effect)
        }
    }

    private fun onSleepTimerFired() {
        if (sleepEditInProgress) return
        val player = mediaSession?.player ?: return
        val firedAt = System.currentTimeMillis()
        val checkpoint = positionSnapshot(
            player, positionEditedAtMs = firedAt, timeListenedSeconds = 0L, useFrozen = false,
        ) ?: return
        sleepEditInProgress = true
        val generationAtStart = loadGeneration
        positionEditFence.markEdited(checkpoint.bookId, firedAt)
        fadeRecoveryVolume?.let { player.volume = it }
        fadeRecoveryVolume = null
        val checkpointSave = serviceScope.launch { persistSnapshot(checkpoint) }
        player.pause()
        serviceScope.launch {
            try {
                checkpointSave.join()
                val rewindSeconds = settingsRepository.settings.first().sleepRewindSeconds
                    .coerceAtLeast(0)
                if (!sleepEditIsCurrent(generationAtStart, checkpoint.bookId, checkpoint.source)) {
                    return@launch
                }
                val rewoundTo = (checkpoint.positionMs - rewindSeconds * 1_000L).coerceAtLeast(0L)
                withContext(Dispatchers.Main.immediate) {
                    smartAutoRewind.onSeekWhilePaused()
                    player.seekTo(rewoundTo)
                    pausedDecoderGuard.onPausedSeek(rewoundTo, currentPlaybackBookMs())
                    sleepRewindUndoStore.recordSleepRewind(
                        rewoundFromMs = checkpoint.positionMs,
                        rewoundToMs = rewoundTo,
                        bookId = checkpoint.bookId,
                        instanceId = checkpoint.source.name,
                        firedAtMs = firedAt,
                    )
                }
                if (!sleepEditIsCurrent(generationAtStart, checkpoint.bookId, checkpoint.source)) {
                    return@launch
                }
                positionSnapshot(
                    player, positionEditedAtMs = firedAt, timeListenedSeconds = 0L, useFrozen = false,
                )?.let { persistSnapshot(it) }
                if (!sleepEditIsCurrent(generationAtStart, checkpoint.bookId, checkpoint.source)) {
                    return@launch
                }
                playbackSessionHolder.showSleepRewind(
                    checkpoint.bookId, checkpoint.source, rewindSeconds, firedAt,
                )
            } finally {
                sleepEditInProgress = false
            }
        }
    }

    private fun undoSleepRewind() {
        val player = mediaSession?.player ?: return
        val identity = currentIdentity() ?: return
        val (bookId, source) = identity
        val editedAt = System.currentTimeMillis()
        val generationAtStart = loadGeneration
        sleepEditInProgress = true
        positionEditFence.markEdited(bookId, editedAt)
        serviceScope.launch {
            try {
                val undo = sleepRewindUndoStore.takeSleepRewindUndo(
                    bookId, source.name, player.currentPosition,
                ) ?: return@launch
                if (!sleepEditIsCurrent(generationAtStart, bookId, source)) return@launch
                withContext(Dispatchers.Main.immediate) {
                    // Explicit Undo is the paused seek; smart resume must not rewind it again.
                    smartAutoRewind.onSeekWhilePaused()
                    player.seekTo(undo.rewoundFromMs)
                    pausedDecoderGuard.onPausedSeek(undo.rewoundFromMs, currentPlaybackBookMs())
                }
                positionSnapshot(
                    player, positionEditedAtMs = editedAt, timeListenedSeconds = 0L, useFrozen = false,
                )?.let { persistSnapshot(it) }
                if (!sleepEditIsCurrent(generationAtStart, bookId, source)) return@launch
                playbackSessionHolder.clearSleepRewindNotice()
            } finally {
                sleepEditInProgress = false
            }
        }
    }

    @VisibleForTesting
    fun simulateFadeAndFireForTest() {
        val player = mediaSession?.player ?: return
        sleepTimerController.cancelTimer()
        fadeRecoveryVolume = player.volume
        player.volume *= 0.1f
        onSleepTimerFired()
    }

    @VisibleForTesting
    fun savePositionAtForTest(positionMs: Long, positionEditedAtMs: Long) {
        val player = mediaSession?.player ?: return
        val snapshot = positionSnapshot(
            player, positionEditedAtMs = positionEditedAtMs, useFrozen = false,
        )?.copy(positionMs = positionMs) ?: return
        serviceScope.launch { persistSnapshot(snapshot) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        // Exit path (F2.5): save, then holder.clear(), in ONE NonCancellable
        // job on the APPLICATION scope. serviceScope dies right below, which
        // is exactly why the save runs on appScope: a permanent delete can
        // never slip between the save and the clear and resurrect the row.
        sleepTimerController.destroy()
        finishPlayback(mediaSession?.player)
        positionSaveLoop?.cancel()
        positionSaveLoop = null
        loadJob?.cancel()
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
        latestInstance = null
    }

    /**
     * The libro.fm ephemeral sample (LIBROFM provider design 3, plan L1.7):
     * ONE media item, tagged [EXTRA_PREVIEW]. Deliberately bypasses the
     * real-book bookkeeping - the session holder is cleared (a preview is
     * not a book: the mini-player and Continue Listening must not show it),
     * preview ticks are SKIPPED by the position-save loop (and
     * `positionSnapshot` would return null for these extras anyway), and
     * nothing touches `lastPlayed`. Starting a real book (loadAndPlay)
     * replaces the item wholesale. The outgoing real book is saved once
     * BEFORE the queue is replaced, and the periodic position-save loop
     * STAYS ALIVE across the preview (report L76/L4911: cancelling it here
     * used to kill periodic saves for the rest of the service's life).
     */
    private fun playPreview(
        title: String,
        author: String,
        url: String,
        artworkUrl: String?,
        mediaId: String = PREVIEW_MEDIA_ID,
        label: String = "Sample",
    ) {
        val player = mediaSession?.player ?: return
        playbackErrorHolder.clear()
        retriedCurrentItem = false
        consecutiveErrors = 0
        recoveryPositionMs = C.TIME_UNSET
        sleepTimerController.cancelTimer()
        currentDetails = null
        saveCurrentPosition(player, force = true)
        loadJob?.cancel()
        rebuildJob?.cancel()
        ++loadGeneration
        userLoadInFlight = false
        playbackSessionHolder.clear()
        val item = MediaItem.Builder()
            .setUri(url)
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("$label — $title")
                    .setArtist(author)
                    .setArtworkUri(artworkUrl?.toUriOrNull())
                    .setExtras(
                        bundleOf(EXTRA_PREVIEW to true) as Bundle,
                    )
                    .build(),
            )
            .build()
        player.setMediaItem(item)
        player.prepare()
        player.playWhenReady = true
        ensurePositionSavingStarted()
    }

    @OptIn(UnstableApi::class)
    private fun loadAndPlay(
        bookId: String,
        source: BookSource,
        chapterId: String?,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        val player = mediaSession?.player ?: return
        ensurePositionSavingStarted()
        sleepTimerController.cancelTimer()
        // A new user request clears the previous load's error banner and its
        // fresh-URL state (F2 review findings 5 and 12), and cancels any
        // error-driven rebuild in flight (re-check finding 1): a rebuild must
        // never re-set a queue AFTER a newer user request.
        playbackErrorHolder.clear()
        retriedCurrentItem = false
        consecutiveErrors = 0
        recoveryPositionMs = C.TIME_UNSET
        // One load at a time (H5): a new request cancels the previous one.
        loadJob?.cancel()
        rebuildJob?.cancel()
        val generation = ++loadGeneration
        userLoadInFlight = true
        loadJob = serviceScope.launch {
            try {
                // Save the OUTGOING book's position before the queue is replaced
                // (F2.5). For the same book this refreshes its row - harmless.
                saveCurrentPosition(player, force = true)

                // F3.1 (H10): the service can be started (media button,
                // restart) without the app ever restoring the ABS session;
                // restore token, host and the storage migrations before the
                // first request. Only ABS books need it, and an ABS storage
                // failure must never fail a public-source book (minor 6).
                if (source == BookSource.ABS_SERVER) {
                    catching { absSessionBootstrap.awaitReady() }
                }

                // The exception is kept (finding 4): an IOException (offline,
                // BookUnavailableOfflineException included) maps to NETWORK.
                val fetched = catching { bookRepository.getBookDetails(bookId, source) }
                val details = fetched.getOrNull()
                val items = details?.let { queueItems(it, source) }
                if (details == null) {
                    // The queue could not be loaded (offline, 404, source
                    // down). ALWAYS publish before stopping: the exit save and
                    // the holder clear happen without any error surfacing
                    // otherwise (F2 review finding 4). Never blank out another
                    // queue that is loaded (F2.4): stop only when nothing
                    // would remain.
                    val kind = if (fetched.exceptionOrNull() is IOException) {
                        PlaybackErrorHolder.Kind.NETWORK
                    } else {
                        PlaybackErrorHolder.Kind.GENERIC
                    }
                    playbackErrorHolder.publish(
                        PlaybackErrorHolder.PlaybackError(
                            bookId, source, kind, canRetry = true,
                            at = System.currentTimeMillis(),
                        ),
                    )
                    if (player.mediaItemCount == 0) {
                        stopSelf()
                    }
                    return@launch
                }
                if (items == null) {
                    // Files or access can disappear between the detail check and
                    // this fresh load. Keep the previous queue intact and tell
                    // the listener why this explicit request could not start.
                    if (playWhenReady) {
                        playbackErrorHolder.publish(
                            PlaybackErrorHolder.PlaybackError(
                                bookId, source, PlaybackErrorHolder.Kind.NO_AUDIO,
                                canRetry = true, at = System.currentTimeMillis(),
                            ),
                        )
                    }
                    if (player.mediaItemCount == 0) {
                        stopSelf()
                    }
                    return@launch
                }

                // Server-side resume (F3.7): a request that replays the SAVED
                // local position (no chapterId, or chapterId+position equal to
                // the saved row) is a RESUME — the server's newer progress may
                // still win (DESIGN's rule). A request that DIFFERS from the
                // saved row is an explicit pick — the server never overrides
                // it. The fetch is ONE item's record with a short bound: a
                // hanging server must not delay playback past the bound (the
                // local value starts playback).
                var startPosition = startPositionMs
                var serverResumeIndex: Int? = null
                if (source == BookSource.ABS_SERVER) {
                    val local = catching {
                        playbackRepository.getPosition(bookId, source)
                    }.getOrNull()
                    if (isResumeRequest(chapterId, startPositionMs, local)) {
                        val server = catching {
                            withTimeoutOrNull(PROGRESS_FETCH_TIMEOUT_MS) { absClient.progress(bookId) }
                        }.getOrNull()
                        val serverPositionMs = serverResumePositionMs(local?.updatedAt, server)
                        if (serverPositionMs != null) {
                            val (index, offsetMs) = mapBookPositionToChapter(details.chapters, serverPositionMs)
                            // Review MINOR-A: a target chapter with an UNKNOWN
                            // duration (not the book's last) could receive an
                            // offset past its real end — Media3 would end the
                            // item and start chapter k+1 at 0:00. Such a start
                            // is rejected: the local position stays.
                            if (isUsableMappedStart(details.chapters, index)) {
                                startPosition = offsetMs
                                // Review MAJOR-R1: the server-resumed chapter
                                // overrides the replayed local chapter — a
                                // newer server position 2min into chapter 3
                                // must start chapter 3, not chapter 1 at
                                // 2min.
                                serverResumeIndex = index
                            }
                        }
                    }
                }

                // The requested chapter may be MISSING from the list (the
                // downloaded-only fallback of a non-playable page, final check
                // finding 6): starting the first listed chapter at the OLD
                // chapter's position would drop the listener into an
                // unrelated chapter mid-way. An unknown chapter id means the
                // position is meaningless too: start at 0.
                // Yandex (plan Y2.4/R2): indexes resolve against the PLAYABLE
                // set (queueItems truncates at the entitlement boundary). A
                // resume targeting a now-locked chapter finds no index in the
                // playable list and clamps to the LAST playable chapter -
                // playback then ends at the boundary with the paywall row.
                val requestedIndex = chapterId?.let { id ->
                    queueItems(details, source)?.indexOfFirst { it.mediaId == id } ?: -1
                } ?: -1
                val clampedRequested = if (requestedIndex < 0 && chapterId != null) {
                    (queueItems(details, source)?.lastIndex ?: -1)
                } else {
                    requestedIndex
                }
                val startIndex = resolveStartIndex(clampedRequested, serverResumeIndex)
                val safePosition = if (clampedRequested >= 0 || serverResumeIndex != null) {
                    startPosition
                } else {
                    0L
                }

                // M14: the user's default speed applies to every freshly built
                // queue. Read BEFORE setMediaItems: a cancellation at this
                // suspension point must not leave a half-built queue in the
                // player (F2 review finding 3).
                val settings = settingsRepository.settings.first()
                val speed = settings.playbackSpeed
                val pitch = d12Settings.pitchForBook(
                    "${source.name}:$bookId", settings.defaultPlaybackPitchSemitones,
                )
                skipSilenceEnabled = d12Settings.skipSilence(settings.skipSilenceEnabled)

                // ONE call: items, start index and start position together, so
                // no transition save can write the incoming book at 0:00
                // (F2.5, H3).
                currentDetails = details
                pausedSnapshot = null
                pausedDecoderGuard = PausedDecoderGuard()
                smartAutoRewind = SmartAutoRewind()
                player.setMediaItems(items, startIndex, if (safePosition >= 0) safePosition else 0L)
                // A stand-down (finding 5) that fired while THIS fetch ran
                // publishes the OLD book's error and its recovery point AFTER
                // this load cleared them - the new book would play under the
                // old book's banner, Retry would switch back to the old book,
                // and the 5s gate would compare the new position with the old
                // one. B's queue is on the player: the stale state dies HERE,
                // in the same Main step (final check, finding 1).
                playbackErrorHolder.clear()
                recoveryPositionMs = C.TIME_UNSET
                // Book A's decoder errors during B's fetch must not carry a
                // count of 2 into B: B's first decoder error would then stop
                // playback instead of skipping (last-check nit a).
                consecutiveErrors = 0
                player.setPlaybackParameters(
                    PlaybackParameters(speed, 2.0.pow(pitch / 12.0).toFloat()),
                )
                (player as? ExoPlayer)?.skipSilenceEnabled = skipSilenceEnabled
                player.prepare()
                // A freshly requested queue position is explicit, not a pause/resume.
                skipNextSmartRewind = true
                player.playWhenReady = playWhenReady

                // Continue-listing removal design 4.4/4.5, wired at the single
                // play-start choke point so playback from ANY surface (search,
                // library, trash detail) restores. The bookkeeping runs
                // NonCancellable: a fast error-driven rebuild cancelling THIS
                // job must not leave a restored book un-restored or the
                // session holder unset (F2 review finding 3). The error-driven
                // rebuild NEVER reaches this block, so a book the listener
                // removed stays removed there (F2.3).
                withContext(NonCancellable) {
                    playbackSessionHolder.set(bookId, source)
                    playbackRepository.restoreFromContinue(bookId, source)
                    // Play-start stamp (F2.5), only for a real play start - a
                    // PAUSED cold-open restore is not a play (finding 14).
                    if (playWhenReady) {
                        playbackRepository.touchLastPlayed(bookId, source)
                    }
                }
            } finally {
                // Only the CURRENT generation clears the in-flight flag
                // (finding 3): a cancelled load's finally runs after the next
                // load bumped the counter and would wrongly clear it. The
                // GENERATION (captured before launch) is compared instead of
                // the job: with Main.immediate the coroutine can complete
                // INLINE, before `loadJob = launch{...}` assigns the field.
                if (loadGeneration == generation) {
                    userLoadInFlight = false
                }
            }
        }
    }

    /**
     * STOP (F2.5/F2.4): end the service at once, then save and clear the
     * holder atomically. `pauseAllPlayersAndStopSelf` stays (F0.5): it
     * withdraws the grace period during which an idle player keeps the service
     * in the foreground - while that period is pending, a notification update
     * still in flight re-asserts the foreground service and the teardown
     * crash returns.
     */
    @OptIn(UnstableApi::class)
    private fun stopPlayback() {
        val player = mediaSession?.player
        sleepTimerController.cancelTimer()
        // Cancel any rebuild in flight and invalidate its generation (second
        // re-check finding 2): a rebuild resuming after STOP would
        // setMediaItems and force playWhenReady = true while the holder is
        // already cleared and the exit save already taken. The generation bump
        // also covers a fetch that is past its last cancellable suspension.
        rebuildJob?.cancel()
        loadGeneration++
        // The in-flight USER load dies with STOP too (final check, finding 2):
        // its setMediaItems/playWhenReady would land after the holder cleared,
        // and the generation bump skips its finally reset, which would leave
        // userLoadInFlight stuck true - every later 403 would then stand down
        // instead of rebuilding for as long as the UI stays bound.
        loadJob?.cancel()
        userLoadInFlight = false
        pauseAllPlayersAndStopSelf()
        finishPlayback(player)
    }

    /**
     * Save, then holder.clear(), in ONE NonCancellable job on the application
     * scope (F2.5). The final ABS push runs in the same job, before the row
     * is released by the holder clear. Runs ONCE: a STOP with no bound
     * controllers also destroys the service right away, and both paths funnel
     * here (finding 11).
     */
    private fun finishPlayback(player: Player?) {
        if (exitStarted) return
        exitStarted = true
        val snapshot = player?.let { positionSnapshot(it) }
        appScope.launch {
            withContext(NonCancellable) {
                if (snapshot != null) persistSnapshot(snapshot)
                playbackSessionHolder.clear()
            }
        }
    }

    /** The one error-policy decision table (F2.3, D7). */
    private enum class ErrorAction { PAUSE_AND_REPORT, SKIP_CHAPTER, REBUILD_WITH_FRESH_URLS }

    private fun classify(error: PlaybackException): Pair<ErrorAction, PlaybackErrorHolder.Kind> {
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
            val responseCode = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            return if (responseCode in REBUILD_HTTP_CODES) {
                ErrorAction.REBUILD_WITH_FRESH_URLS to PlaybackErrorHolder.Kind.AUTH
            } else {
                // Other HTTP statuses (5xx and friends): server-side trouble,
                // treated like a lost connection - pause, keep the position.
                ErrorAction.PAUSE_AND_REPORT to PlaybackErrorHolder.Kind.SERVER
            }
        }
        return when (error.errorCode) {
            // Network class: pause, keep the position, publish (no skipping).
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            -> ErrorAction.PAUSE_AND_REPORT to PlaybackErrorHolder.Kind.NETWORK

            // Decoder/format/parse class: skip the chapter, capped.
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            -> ErrorAction.SKIP_CHAPTER to PlaybackErrorHolder.Kind.CONTENT

            else -> ErrorAction.PAUSE_AND_REPORT to PlaybackErrorHolder.Kind.GENERIC
        }
    }

    private fun isPreviewItem(player: Player): Boolean =
        player.currentMediaItem?.mediaMetadata?.extras?.getBoolean(EXTRA_PREVIEW) == true

    private val playerListener = object : Player.Listener {

        override fun onPlayerError(error: PlaybackException) {
            val player = mediaSession?.player ?: return
            // The detail screen observes preview errors directly. Never rebuild
            // a full-book queue or leave a preview error on an unrelated book.
            if (player.currentMediaItem?.mediaMetadata?.extras?.getBoolean(EXTRA_PREVIEW) == true) {
                player.pause()
                return
            }
            val (action, kind) = classify(error)
            if (action == ErrorAction.SKIP_CHAPTER && pausedDecoderGuard.onDecoderError(
                    // ExoPlayer clears isPlaying before onPlayerError even when the
                    // failure interrupted active playback; playWhenReady retains the
                    // user's paused vs playing intent for this paused-only quarantine.
                    isPlaying = player.isPlaying || player.playWhenReady,
                    reportedPositionMs = player.currentPosition,
                    reportedDurationMs = player.duration.takeIf { it > 0L },
                )
            ) {
                sleepTimerController.onPlaybackChanged(false)
                return
            }
            when (action) {
                ErrorAction.PAUSE_AND_REPORT -> pauseAndReport(kind)
                ErrorAction.SKIP_CHAPTER -> skipChapter(player, kind)
                ErrorAction.REBUILD_WITH_FRESH_URLS -> rebuildWithFreshUrls(player, kind)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (errorSkipInProgress) {
                // Never save a position for an error-driven transition (F2.3).
                errorSkipInProgress = false
                return
            }
            if (pausedDecoderGuard.shouldIgnoreTransition()) return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                // A queue replacement saves the outgoing book itself before
                // setMediaItems (F2.5); a save here would write the incoming
                // book at 0:00.
                return
            }
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                // A healthy auto-advance is genuine progress: reset the error
                // state here as well as in the tick (finding 2 - READY alone
                // proves nothing; a CDN can 403 a later range request).
                resetRecoveryState()
            }
            saveCurrentPosition(mediaSession?.player, force = true)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                // An error-driven skip delivers IDLE/ENDED transitions after
                // seekToNext(): those saves are suppressed like the transition
                // ones (finding 8).
                if (!errorSkipInProgress) {
                    mediaSession?.player?.let { saveCurrentPosition(it, force = true) }
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val player = mediaSession?.player ?: return
            sleepTimerController.onPlaybackChanged(isPlaying)
            if (!isPlaying) {
                if (!isPreviewItem(player)) smartAutoRewind.onPause()
                pausedSnapshot = positionSnapshot(player, useFrozen = false)
                pausedDecoderGuard.onPause(player.currentPosition, currentPlaybackBookMs())
                // (finding 8) same suppression as above.
                if (errorSkipInProgress) return
                saveCurrentPosition(player, force = true)
                return
            }
            if (!pausedDecoderGuard.canPlay()) return
            if (!isPreviewItem(player)) {
                val smartTarget = smartAutoRewind.resumePosition(
                    currentPositionMs = player.currentPosition,
                    playbackSpeed = player.playbackParameters.speed,
                )
                if (skipNextSmartRewind) {
                    skipNextSmartRewind = false
                } else if (smartTarget != null && smartTarget != player.currentPosition) {
                    player.seekTo(smartTarget)
                }
            }
            pausedSnapshot = null
            // isPlaying == true is NOT a reset point (finding 2): READY fires
            // on every recovery attempt, so a source that 403s a later range
            // request would loop rebuild -> READY -> 403. The tick and AUTO
            // transitions reset.
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) {
                sleepTimerController.onPlaybackChanged(false)
            } else if (!pausedDecoderGuard.canPlay()) {
                mediaSession?.player?.let(::rebuildPausedDecoder)
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val player = mediaSession?.player ?: return
            if (!player.isPlaying) {
                if (!isPreviewItem(player)) smartAutoRewind.onSeekWhilePaused()
                pausedSnapshot = positionSnapshot(player, useFrozen = false)
                pausedDecoderGuard.onPausedSeek(player.currentPosition, currentPlaybackBookMs())
            }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            val clamped = playbackParameters.pitch.coerceIn(MIN_PITCH, MAX_PITCH)
            if (clamped != playbackParameters.pitch) {
                mediaSession?.player?.setPlaybackParameters(
                    PlaybackParameters(playbackParameters.speed, clamped),
                )
            }
        }
    }

    private fun pauseAndReport(kind: PlaybackErrorHolder.Kind) {
        mediaSession?.player?.pause()
        // The recovery gate (re-check finding 2): the pause position is the
        // recovery point, so a plain resume (mini-player play, notification,
        // Bluetooth) clears the banner once playback runs ~10 s past it - not
        // only via an AUTO transition.
        recoveryPositionMs = mediaSession?.player?.currentPosition?.coerceAtLeast(0) ?: C.TIME_UNSET
        val identity = currentIdentity()
        playbackErrorHolder.publish(
            PlaybackErrorHolder.PlaybackError(
                bookId = identity?.first,
                source = identity?.second,
                kind = kind,
                canRetry = true,
                at = System.currentTimeMillis(),
            ),
        )
    }

    private fun skipChapter(player: Player, kind: PlaybackErrorHolder.Kind) {
        consecutiveErrors++
        if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS || !player.hasNextMediaItem()) {
            // Cap reached (or the queue ends here): stop trying, publish.
            player.pause()
            // The recovery point at the cap, same as pauseAndReport (finding 2).
            recoveryPositionMs = player.currentPosition.coerceAtLeast(0)
            val identity = currentIdentity()
            playbackErrorHolder.publish(
                PlaybackErrorHolder.PlaybackError(
                    bookId = identity?.first,
                    source = identity?.second,
                    kind = kind,
                    canRetry = true,
                    at = System.currentTimeMillis(),
                ),
            )
            return
        }
        val resumeWhenReady = player.playWhenReady
        errorSkipInProgress = true
        player.seekToNext()
        player.prepare()
        skipNextSmartRewind = true
        player.playWhenReady = resumeWhenReady
        // The recovery gate (finding 2): the counters reset only when the tick
        // sees ~10 s of playback past this point (or an AUTO transition).
        recoveryPositionMs = player.currentPosition.coerceAtLeast(0)
    }

    /** A paused decoder quarantine reopens only through the latest generation's rebuild. */
    private fun rebuildPausedDecoder(player: Player) {
        if (rebuildingPausedDecoder) return
        val identity = currentIdentity() ?: return
        val generation = pausedDecoderGuard.rebuildGeneration
        val userGeneration = loadGeneration
        val currentIndex = player.currentMediaItemIndex
        val currentChapterId = pausedSnapshot?.chapterId ?: player.currentMediaItem?.mediaId
        val positionMs = pausedDecoderGuard.frozenPausedPositionMs ?: player.currentPosition
        rebuildingPausedDecoder = true
        player.playWhenReady = false
        rebuildJob = serviceScope.launch {
            try {
                val details = catching {
                    bookRepository.getBookDetails(identity.first, identity.second)
                }.getOrNull() ?: return@launch
                val items = queueItems(details, identity.second) ?: return@launch
                if (generation != pausedDecoderGuard.rebuildGeneration || userGeneration != loadGeneration) {
                    return@launch
                }
                if (!pausedDecoderGuard.onRebuilt(generation)) return@launch
                val byId = currentChapterId?.let { id -> items.indexOfFirst { it.mediaId == id } } ?: -1
                val index = if (byId >= 0) byId else currentIndex.coerceAtMost(items.lastIndex)
                val resumePosition = if (byId >= 0) positionMs else 0L
                currentDetails = details
                player.setMediaItems(items, index, resumePosition)
                player.prepare()
                pausedSnapshot = null
                skipNextSmartRewind = true
                player.playWhenReady = true
            } finally {
                rebuildingPausedDecoder = false
            }
        }
    }

    /**
     * 401/403/404/410: re-resolve the details once (fresh URLs; ABS's own
     * `withAuthRetry` handles a 401 on `item()` upstream) and rebuild the
     * queue at the CURRENT chapter and position. The rebuild path deliberately
     * does NOT call restoreFromContinue or re-set the session holder, so a
     * book the listener removed stays removed (F2.3).
     */
    private fun rebuildWithFreshUrls(player: Player, kind: PlaybackErrorHolder.Kind) {
        val identity = currentIdentity()
        if (identity == null) {
            pauseAndReport(PlaybackErrorHolder.Kind.GENERIC)
            return
        }
        val (bookId, source) = identity
        if (retriedCurrentItem) {
            // The fresh-URL rebuild already ran for this item: unrecoverable.
            pauseAndReport(kind)
            return
        }
        if (userLoadInFlight) {
            // A user PLAY_BOOK is loading and will replace this queue with
            // fresh details anyway (finding 3): cancelling it here stranded a
            // fast 403 between cancel and the bookkeeping - the book played
            // while still trashed, and a listener's brand-new request could
            // be dropped. Second re-check finding 5: stand down LOUDLY -
            // pause and publish, else the player sits idle with no banner if
            // the 403 landed in the bookkeeping window.
            player.pause()
            recoveryPositionMs = player.currentPosition.coerceAtLeast(0)
            playbackErrorHolder.publish(
                PlaybackErrorHolder.PlaybackError(
                    bookId, source, kind, canRetry = true, at = System.currentTimeMillis(),
                ),
            )
            return
        }
        retriedCurrentItem = true
        val currentIndex = player.currentMediaItemIndex
        val currentChapterId = player.currentMediaItem?.mediaId
        val positionMs = player.currentPosition.coerceAtLeast(0)
        val resumeWhenReady = player.playWhenReady
        // The generation snapshots the user-request counter (re-check finding
        // 1) as a BACKSTOP behind the rebuildJob cancellation above: when the
        // new PLAY_BOOK lands, the cancellation surfaces on the fetch's return
        // to Main and the rebuild dies there. The snapshot only matters for a
        // fetch that slips past that cancellation; without it, such a rebuild
        // would re-set book A over the user's book B while the holder named B.
        val generationAtStart = loadGeneration
        rebuildJob = serviceScope.launch {
            val details = catching { bookRepository.getBookDetails(bookId, source) }.getOrNull()
            if (generationAtStart != loadGeneration) {
                // A newer user request exists: anything we do here would
                // override it (queue, holder, recovery point).
                return@launch
            }
            val items = details?.let { queueItems(it, source) }
            if (items == null) {
                // Re-resolve failed: pause where we are, keep the position.
                // The pause position is the recovery point (finding 2 gaps):
                // a plain resume must still be able to clear the banner via
                // the 5s gate, not only via an AUTO transition.
                player.pause()
                recoveryPositionMs = player.currentPosition.coerceAtLeast(0)
                playbackErrorHolder.publish(
                    PlaybackErrorHolder.PlaybackError(
                        bookId, source, kind, canRetry = true, at = System.currentTimeMillis(),
                    ),
                )
                return@launch
            }
            // The fresh list may have SHRUNK or dropped the chapter (finding 9
            // + final check finding 6): the old index can point past its end
            // (IllegalSeekPositionException), and an unknown chapter makes the
            // old position meaningless. Look the chapter up by id IN THE
            // FILTERED MEDIA IDS - queueItems may drop unplayable rows
            // (LIBROFM design 7/plan L3.4), so raw-chapter indexes diverge
            // from the built items; when it is gone, clamp the index and
            // restart THAT chapter at 0.
            val byId = currentChapterId?.let { id ->
                items.indexOfFirst { it.mediaId == id }
            } ?: -1
            val index = if (byId >= 0) byId else currentIndex.coerceAtMost(items.size - 1)
            val resumePosition = if (byId >= 0) positionMs else 0L
            player.setMediaItems(items, index, resumePosition)
            player.prepare()
            skipNextSmartRewind = true
            player.playWhenReady = resumeWhenReady
            // The recovery gate (finding 2): counters reset only after ~10 s
            // of playback past this point in the 5s tick.
            recoveryPositionMs = resumePosition
        }
    }

    /** The genuine-progress reset (finding 2): counters and the stale banner. */
    private fun resetRecoveryState() {
        consecutiveErrors = 0
        retriedCurrentItem = false
        recoveryPositionMs = C.TIME_UNSET
        playbackErrorHolder.clear()
    }

    private fun currentIdentity(): Pair<String, BookSource>? {
        val extras = mediaSession?.player?.currentMediaItem?.mediaMetadata?.extras ?: return null
        val bookId = extras.getString(EXTRA_TAG_BOOK_ID) ?: return null
        val sourceName = extras.getString(EXTRA_TAG_SOURCE) ?: return null
        val source = playbackSourceFromStored(sourceName) ?: return null
        return bookId to source
    }

    /** A suspended sleep continuation may mutate only the item and load generation it captured. */
    private fun sleepEditIsCurrent(generationAtStart: Int, bookId: String, source: BookSource): Boolean =
        generationAtStart == loadGeneration && currentIdentity() == (bookId to source)

    /** The chapter MediaItems of a queue; null for an empty (unplayable) chapter list. */
    private fun queueItems(details: BookDetails, source: BookSource): List<MediaItem>? {
        if (details.chapters.isEmpty()) return null
        // Entitlement boundary (Yandex plan Y2.4/R2): the queue is the current
        // session's PLAYABLE set - playback stops cleanly at the end of the
        // last playable chapter; locked rows render the paywall affordances in
        // the detail UI, never the queue.
        // LIBRO_FM (LIBROFM provider design 6/7, plan L3.4): the playability
        // predicate filters the whole set - chapters without existing local
        // audio NEVER enter a queue (the audioUrl="" sentinel makes the
        // chapterUri remote fallback unreachable for this source).
        val playable = when {
            // YouTube: filter playability explicitly — NEVER mark interior items locked
            // (the `takeWhile { !it.locked }` arm below would truncate everything after it).
            source == BookSource.YOUTUBE ->
                details.chapters.filter { !it.locked && (it.audioUrl.isNotBlank() || it.localPath != null) }
            source == BookSource.LIBRO_FM && details.requiresDrm == true -> return null
            source == BookSource.LIBRO_FM ->
                details.chapters.filter { LibroFmPlayback.isPlayable(it) }
            details.chapters.any { it.locked } ->
                details.chapters.takeWhile { !it.locked }
            else ->
                details.chapters
        }
        if (playable.isEmpty()) return null
        return playable.map { chapter -> buildMediaItem(chapter, details, source) }
    }

    private fun buildMediaItem(chapter: Chapter, details: BookDetails, source: BookSource): MediaItem {
        return MediaItem.Builder()
            .setUri(chapterUri(chapter))
            .setMediaId(chapter.id)
            .apply {
                // akniga delivers ONE MP3 per book with chapters as time
                // offsets, so every chapter must be clipped to its range:
                // without an end boundary, playback runs past the chapter
                // into the next one and auto-advance never fires. Clipping
                // keeps working for a downloaded akniga file too, because the
                // book's chapters share one file (F4.1).
                // LibriVox chapters are separate files - natural
                // end-of-item works there, no clipping needed.
                if (source == BookSource.AKNINGA || source == BookSource.YOUTUBE) {
                    // YouTube timestamp chapters share one video's audioUrl with startOffsetMs
                    // (Akniga pattern); playlist chapters have startOffsetMs=0 and their own URL.
                    // end = start + duration keeps playback from bleeding into the next chapter.
                    val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(chapter.startOffsetMs)
                    if (chapter.durationMs != null && chapter.durationMs > 0) {
                        clipBuilder.setEndPositionMs(chapter.startOffsetMs + chapter.durationMs)
                    }
                    setClippingConfiguration(clipBuilder.build())
                    if (source == BookSource.YOUTUBE) {
                        // Explicit progressive MP4 MIME: link URLs have no file extension and
                        // downloaded YouTube files are always M4A (DASH/SABR never emitted).
                        setMimeType(androidx.media3.common.MimeTypes.AUDIO_MP4)
                    }
                }
                // Yandex PARTIAL chapters (fullDurationMs set, plan R3): the
                // served media overshoots the stated preview by up to one 10s
                // HLS segment - clip to the stated duration so the window edge
                // is exact (Y0.8 verdict: the server truncates to ~preview +
                // segment; the clip makes the rendered boundary match the UI's
                // number).
                else if (source == BookSource.YANDEX_BOOKS &&
                    chapter.fullDurationMs != null && chapter.durationMs != null &&
                    chapter.durationMs > 0
                ) {
                    setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionMs(chapter.durationMs)
                            .build(),
                    )
                }
            }
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(chapter.title)
                    .setArtist(details.book.author)
                    .setAlbumTitle(details.book.title)
                    .setArtworkUri(details.book.coverUrl?.toUriOrNull())
                    // Book/chapter identity travels in metadata extras because
                    // MediaItem has no generic tag slot in Media3 1.11
                    .setExtras(
                        bundleOf(
                            EXTRA_TAG_BOOK_ID to details.book.id,
                            EXTRA_TAG_SOURCE to source.name,
                            EXTRA_TAG_CHAPTER_ID to chapter.id,
                            EXTRA_TAG_CHAPTER_START_MS to chapter.startOffsetMs,
                        ) as Bundle,
                    )
                    .build(),
            )
            .build()
    }

    /**
     * Downloaded chapters play from their local file (F2.1, C2): the path
     * reaches the player through the BookCache read-back in getBookDetails
     * (F1.3). A missing or deleted file falls back to the remote URL.
     */
    private fun chapterUri(chapter: Chapter): Uri {
        val local = chapter.localPath
        if (!local.isNullOrBlank()) {
            val file = File(local)
            if (file.exists()) return Uri.fromFile(file)
        }
        return Uri.parse(chapter.audioUrl)
    }

    /**
     * Idempotently ensures the position-save loop is active (called from
     * `onCreate`, `loadAndPlay` and `playPreview`). The loop survives preview
     * transitions — preview ticks skip BOTH recovery checks and position
     * saves — and reads `mediaSession?.player` on every tick through a
     * provider rather than capturing a potentially stale player instance.
     */
    private fun ensurePositionSavingStarted() {
        val loop = positionSaveLoop ?: PositionSaveLoop(
            scope = serviceScope,
            intervalMs = POSITION_SAVE_INTERVAL_MS,
            isPreviewNow = {
                mediaSession?.player?.currentMediaItem?.mediaMetadata?.extras
                    ?.getBoolean(EXTRA_PREVIEW) == true
            },
            onCheckRecovery = {
                mediaSession?.player?.let { checkRecoveryProgress(it) }
            },
            onSavePosition = {
                mediaSession?.player?.let { saveCurrentPosition(it) }
            },
        ).also { positionSaveLoop = it }
        loop.ensureStarted()
    }

    /**
     * The recovery gate (finding 2): counters and the stale error banner
     * reset once playback has really progressed ~10 s PAST the recovery
     * point. READY alone proves nothing - a CDN that 403s a later range
     * request reaches READY on every loop.
     */
    private fun checkRecoveryProgress(player: Player) {
        if (recoveryPositionMs == C.TIME_UNSET) return
        if (player.isPlaying &&
            player.currentPosition >= recoveryPositionMs + RECOVERY_PROGRESS_MS
        ) {
            resetRecoveryState()
        }
    }

    private fun saveCurrentPosition(player: Player?, force: Boolean = false) {
        if (player == null || sleepEditInProgress) return
        if (!force && !player.isPlaying) return
        val snapshot = positionSnapshot(player) ?: return
        serviceScope.launch { persistSnapshot(snapshot) }
    }

    /** Reads the position data off the player synchronously, before anything can release it. */
    private fun positionSnapshot(
        player: Player,
        positionEditedAtMs: Long = System.currentTimeMillis(),
        timeListenedSeconds: Long? = null,
        useFrozen: Boolean = true,
    ): PositionSnapshot? {
        val extras = player.currentMediaItem?.mediaMetadata?.extras ?: return null
        val currentBookId = extras.getString(EXTRA_TAG_BOOK_ID) ?: return null
        val frozen = pausedSnapshot?.takeIf { useFrozen && !player.isPlaying && it.bookId == currentBookId }
        val bookId = frozen?.bookId ?: currentBookId
        val chapterId = frozen?.chapterId ?: extras.getString(EXTRA_TAG_CHAPTER_ID) ?: return null
        val source = frozen?.source ?: playbackSourceFromStored(
            extras.getString(EXTRA_TAG_SOURCE),
        ) ?: return null
        return PositionSnapshot(
            bookId = bookId,
            source = source,
            chapterId = chapterId,
            positionMs = (frozen?.positionMs ?: player.currentPosition).coerceAtLeast(0),
            durationMs = player.duration.coerceAtLeast(0),
            isAbs = source == BookSource.ABS_SERVER,
            positionEditedAtMs = positionEditedAtMs,
            timeListenedSeconds = timeListenedSeconds,
        )
    }

    private data class PositionSnapshot(
        val bookId: String,
        val source: BookSource,
        val chapterId: String,
        val positionMs: Long,
        val durationMs: Long,
        val isAbs: Boolean,
        val positionEditedAtMs: Long,
        val timeListenedSeconds: Long?,
    )

    private suspend fun persistSnapshot(snapshot: PositionSnapshot) {
        if (snapshot.isAbs) {
            // The ABS push runs through the reporter seam (F2.5, A17); F3.7's
            // coordinate mapping (chapter start offset + position, book
            // duration) lives behind it.
            catching {
                progressReporter.report(
                    bookId = snapshot.bookId,
                    chapterId = snapshot.chapterId,
                    positionMs = snapshot.positionMs,
                    durationMs = snapshot.durationMs,
                    positionEditedAtMs = snapshot.positionEditedAtMs,
                    timeListenedSeconds = snapshot.timeListenedSeconds,
                )
            }
        }
        positionEditFence.withWrite(snapshot.bookId, snapshot.positionEditedAtMs) {
            catching {
                playbackRepository.savePosition(
                    PlaybackPosition(
                        bookId = snapshot.bookId,
                        bookSource = snapshot.source,
                        chapterId = snapshot.chapterId,
                        positionMs = snapshot.positionMs,
                        updatedAt = snapshot.positionEditedAtMs,
                    ),
                )
            }
        }
    }

    private fun sessionActivityIntent(): PendingIntent {
        val intent = android.content.Intent(this, MainActivity::class.java).apply {
            flags = android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun String.toUriOrNull(): Uri? = catching { Uri.parse(this) }.getOrNull()
}
