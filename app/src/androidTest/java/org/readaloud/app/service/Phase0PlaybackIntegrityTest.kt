// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.session.MediaController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlin.math.pow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.PlaybackServiceTearDown

/** Device integration of D12 on the real ExoPlayer, MediaSession and own-controller channel. */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@UninstallModules(ProgressReporterModule::class)
@MediumTest
class Phase0PlaybackIntegrityTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    private val recordingProgressReporter = sharedRecordingProgressReporter

    @BindValue
    @JvmField
    val progressReporter: ProgressReporter = sharedRecordingProgressReporter

    @BindValue
    @JvmField
    val pinnedPositionEditFence: PlaybackPositionEditFence = sharedPositionEditFence

    @Inject lateinit var sessionHolder: PlaybackSessionHolder
    @Inject lateinit var positionEditFence: PlaybackPositionEditFence

    private lateinit var context: Context
    private var controller: MediaController? = null
    private var secondController: MediaController? = null
    private val sendScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Before
    fun setUp() {
        hiltRule.inject()
        context = ApplicationProvider.getApplicationContext()
        FakeHolder.reset()
        recordingProgressReporter.editFence = positionEditFence
        recordingProgressReporter.calls.clear()
        recordingProgressReporter.beforeRecord = null
        val audio = File(context.filesDir, "phase0-integrity.wav")
        if (!audio.exists()) audio.writeBytes(wavBytes(seconds = 90))
        setDetails(audio)
    }

    @After
    fun tearDown() {
        runCatching { secondController?.let { PlaybackServiceTearDown.onMain { it.release() } } }
        runCatching {
            val target = controller
            if (target != null && PlaybackService.latestInstance != null) {
                stopServiceWith(target)
            } else if (PlaybackService.latestInstance != null) {
                PlaybackServiceTearDown.stopAndSettle(context)
            }
        }
        runCatching { controller?.let { PlaybackServiceTearDown.onMain { it.release() } } }
        controller = null
        secondController = null
        sendScope.cancel()
        recordingProgressReporter.beforeRecord = null
    }

    @Test
    fun timerEndPausesRestoresAndPushesZeroListeningTime() {
        startQueue(positionMs = 45_000, playWhenReady = true)
        sendCommand(COMMAND_START_TIMER, Bundle().apply { putLong(ARG_MINUTES, 30) })
        recordingProgressReporter.calls.clear()
        FakeHolder.playbackRepository.saveCalls.clear()

        invokeService("simulateFadeAndFireForTest")

        PlaybackServiceTearDown.waitUntil {
            val c = requireController()
            !c.isPlaying && !c.playWhenReady && c.currentPosition in 14_000..16_000
        }
        assertEquals(1f, PlaybackServiceTearDown.onMain { requireController().volume }, 0.01f)
        PlaybackServiceTearDown.waitUntil {
            recordingProgressReporter.calls.any { it.positionMs in 14_000..16_000 && it.timeListenedSeconds == 0L }
        }
        val rewindPush = recordingProgressReporter.calls.last { it.positionMs in 14_000..16_000 }
        assertEquals(0L, rewindPush.timeListenedSeconds)
        assertNotNull(rewindPush.positionEditedAtMs)
        PlaybackServiceTearDown.waitUntil {
            FakeHolder.playbackRepository.saveCalls.any {
                it.positionMs in 14_000..16_000 && it.updatedAt == rewindPush.positionEditedAtMs
            }
        }
        val checkpoint = recordingProgressReporter.calls.first { it.positionMs in 44_000..46_000 }
        assertEquals(checkpoint.positionEditedAtMs, rewindPush.positionEditedAtMs)
        assertEquals(0L, checkpoint.timeListenedSeconds)
    }

    @Test
    fun undoPrecedesSmartRewindAcrossServiceRestart() {
        startQueue(positionMs = 45_000, playWhenReady = true)
        invokeService("simulateFadeAndFireForTest")
        PlaybackServiceTearDown.waitUntil { requireController().currentPosition in 14_000..16_000 }
        val undoStore = SleepRewindUndoStore(FakeHolder.settingsDataStore)
        PlaybackServiceTearDown.waitUntil {
            runBlocking { undoStore.peekSleepRewindUndo(BOOK_ID, BookSource.ABS_SERVER.name) } != null
        }

        stopAndReleaseController()
        startQueue(positionMs = 15_000, playWhenReady = true)
        PlaybackServiceTearDown.onMain { requireController().pause() }
        PlaybackServiceTearDown.waitUntil { !requireController().isPlaying }
        sendCommand(COMMAND_UNDO_SLEEP)

        PlaybackServiceTearDown.waitUntil { requireController().currentPosition in 44_000..46_000 }
        assertNull(runBlocking {
            undoStore.peekSleepRewindUndo(BOOK_ID, BookSource.ABS_SERVER.name)
        })
        PlaybackServiceTearDown.onMain { requireController().play() }
        PlaybackServiceTearDown.waitUntil { requireController().isPlaying }
        assertTrue(
            "Undo owns the resume; smart rewind must not rewind it a second time",
            PlaybackServiceTearDown.onMain { requireController().currentPosition } >= 43_000,
        )
    }

    @Test
    fun pitchSpeedSkipSilenceAndLockscreenPreserveParameters() {
        startQueue(positionMs = 45_000, playWhenReady = false)
        sendCommand(COMMAND_SET_PITCH, Bundle().apply { putInt(ARG_PITCH, 2) })
        val expectedPitch = 2.0.pow(2.0 / 12.0).toFloat()
        PlaybackServiceTearDown.waitUntil {
            requireController().playbackParameters.pitch == expectedPitch
        }

        PlaybackServiceTearDown.onMain { requireController().setPlaybackSpeed(1.5f) }
        PlaybackServiceTearDown.waitUntil { requireController().playbackParameters.speed == 1.5f }
        assertParameters(1.5f, expectedPitch, false)

        sendCommand(COMMAND_SKIP_SILENCE, Bundle().apply { putBoolean(ARG_ENABLED, true) })
        PlaybackServiceTearDown.waitUntil { serviceBoolean("skipSilenceEnabled") }
        PlaybackServiceTearDown.onMain { requireController().setPlaybackSpeed(1.25f) }
        assertParameters(1.25f, expectedPitch, true)

        // A second controller uses the same system transport surface as lockscreen media controls.
        secondController = PlaybackServiceTearDown.connectController(context)
        PlaybackServiceTearDown.onMain { secondController!!.setPlaybackSpeed(0.75f) }
        PlaybackServiceTearDown.waitUntil { requireController().playbackParameters.speed == 0.75f }
        assertParameters(0.75f, expectedPitch, true)

        sendCommand(COMMAND_SET_PITCH, Bundle().apply { putInt(ARG_PITCH, 99) })
        val clampedPitch = 2.0.pow(6.0 / 12.0).toFloat()
        PlaybackServiceTearDown.waitUntil { requireController().playbackParameters.pitch == clampedPitch }
        startQueue(positionMs = 45_000, playWhenReady = false)
        assertParameters(1f, clampedPitch, true)
    }

    @Test
    fun pausedDecoderRebuildAndSensorCleanupAreGenerationSafe() {
        startQueue(positionMs = 45_000, playWhenReady = true)
        sendCommand(COMMAND_SHAKE_MODE, Bundle().apply { putString(ARG_SHAKE_MODE, "ADD_TIME") })
        sendCommand(COMMAND_START_TIMER, Bundle().apply { putLong(ARG_MINUTES, 30) })
        PlaybackServiceTearDown.waitUntil { serviceBoolean("shakeSensorRegistered") }
        PlaybackServiceTearDown.onMain { requireController().pause() }
        PlaybackServiceTearDown.waitUntil { !serviceBoolean("shakeSensorRegistered") }
        sendCommand(COMMAND_CANCEL_TIMER)

        val invalid = File(context.filesDir, "phase0-invalid.mp3")
        invalid.writeBytes("not an audio stream".toByteArray())
        setDetails(invalid)
        startQueue(positionMs = 0, playWhenReady = false)
        PlaybackServiceTearDown.waitUntil { decoderGuard().quarantined }
        val staleGeneration = decoderGuard().rebuildGeneration - 1

        setDetails(File(context.filesDir, "phase0-integrity.wav"))
        PlaybackServiceTearDown.onMain { requireController().play() }
        PlaybackServiceTearDown.waitUntil {
            requireController().isPlaying && !decoderGuard().quarantined
        }
        assertFalse(PlaybackServiceTearDown.onMain { decoderGuard().onRebuilt(staleGeneration) })
        assertFalse(serviceBoolean("shakeSensorRegistered"))
    }

    @Test
    fun staleSaveCannotOverwriteSleepEditFence() {
        startQueue(positionMs = 45_000, playWhenReady = false)
        recordingProgressReporter.calls.clear()
        FakeHolder.playbackRepository.saveCalls.clear()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        recordingProgressReporter.beforeRecord = {
            entered.complete(Unit)
            release.await()
        }

        invokeService("simulateFadeAndFireForTest")
        runBlocking { withTimeout(10_000) { entered.await() } }
        invokeService("savePositionAtForTest", 44_000L, 1L)
        recordingProgressReporter.beforeRecord = null
        release.complete(Unit)

        PlaybackServiceTearDown.waitUntil {
            recordingProgressReporter.calls.any { it.positionMs in 14_000..16_000 }
        }
        assertTrue(recordingProgressReporter.calls.none { it.positionEditedAtMs == 1L })
        assertTrue(FakeHolder.playbackRepository.saveCalls.none { it.updatedAt == 1L })
        assertTrue(FakeHolder.playbackRepository.saveCalls.none { it.positionMs == 44_000L })
        assertEquals(15_000L, recordingProgressReporter.calls.last().positionMs)
    }

    @Test
    fun sleepContinuationAfterPlayBookDoesNotRewindReplacement() {
        startQueue(positionMs = 45_000, playWhenReady = false)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        recordingProgressReporter.beforeRecord = {
            entered.complete(Unit)
            release.await()
        }

        invokeService("simulateFadeAndFireForTest")
        runBlocking { withTimeout(10_000) { entered.await() } }
        setDetails(
            File(context.filesDir, "phase0-integrity.wav"),
            bookId = REPLACEMENT_BOOK_ID,
            chapterId = REPLACEMENT_CHAPTER_ID,
        )
        startQueue(
            positionMs = 60_000,
            playWhenReady = false,
            bookId = REPLACEMENT_BOOK_ID,
            chapterId = REPLACEMENT_CHAPTER_ID,
        )
        recordingProgressReporter.beforeRecord = null
        release.complete(Unit)

        PlaybackServiceTearDown.waitUntil { !serviceBoolean("sleepEditInProgress") }
        assertEquals(
            REPLACEMENT_CHAPTER_ID,
            PlaybackServiceTearDown.onMain { requireController().currentMediaItem?.mediaId },
        )
        assertEquals(
            60_000L,
            PlaybackServiceTearDown.onMain { requireController().currentPosition },
        )
        assertTrue(recordingProgressReporter.calls.none { it.positionMs in 14_000..16_000 })
        assertTrue(FakeHolder.playbackRepository.saveCalls.none { it.bookId == REPLACEMENT_BOOK_ID })
        val undoStore = SleepRewindUndoStore(FakeHolder.settingsDataStore)
        assertNull(runBlocking { undoStore.peekSleepRewindUndo(BOOK_ID, BookSource.ABS_SERVER.name) })
        assertNull(sessionHolder.sleepRewindNotice.value)
    }

    @Test
    fun undoContinuationAfterItemChangeDoesNotSeekReplacement() {
        startQueue(positionMs = 45_000, playWhenReady = false)
        invokeService("simulateFadeAndFireForTest")
        PlaybackServiceTearDown.waitUntil { requireController().currentPosition in 14_000..16_000 }
        PlaybackServiceTearDown.waitUntil { !serviceBoolean("sleepEditInProgress") }

        val lockEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val lockScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val lockJob = lockScope.launch {
            FakeHolder.settingsDataStore.updateData { prefs ->
                lockEntered.complete(Unit)
                release.await()
                prefs
            }
        }
        try {
            runBlocking { withTimeout(10_000) { lockEntered.await() } }
            sendCommand(COMMAND_UNDO_SLEEP)
            PlaybackServiceTearDown.waitUntil { serviceBoolean("sleepEditInProgress") }

            val replacement = MediaItem.Builder()
                .setUri(Uri.fromFile(File(context.filesDir, "phase0-integrity.wav")))
                .setMediaId(REPLACEMENT_CHAPTER_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("Replacement")
                        .setExtras(
                            Bundle().apply {
                                putString(PlaybackService.EXTRA_TAG_BOOK_ID, REPLACEMENT_BOOK_ID)
                                putString(PlaybackService.EXTRA_TAG_SOURCE, BookSource.ABS_SERVER.name)
                                putString(PlaybackService.EXTRA_TAG_CHAPTER_ID, REPLACEMENT_CHAPTER_ID)
                            },
                        )
                        .build(),
                )
                .build()
            PlaybackServiceTearDown.onMain {
                requireController().setMediaItem(replacement, 60_000L)
                requireController().prepare()
            }
            PlaybackServiceTearDown.waitUntil {
                requireController().currentMediaItem?.mediaId == REPLACEMENT_CHAPTER_ID &&
                    requireController().currentPosition == 60_000L
            }
            val reportsBeforeRelease = recordingProgressReporter.calls.size
            release.complete(Unit)
            runBlocking { withTimeout(10_000) { lockJob.join() } }

            PlaybackServiceTearDown.waitUntil { !serviceBoolean("sleepEditInProgress") }
            assertEquals(
                60_000L,
                PlaybackServiceTearDown.onMain { requireController().currentPosition },
            )
            assertEquals(reportsBeforeRelease, recordingProgressReporter.calls.size)
            assertTrue(
                FakeHolder.playbackRepository.saveCalls.none {
                    it.bookId == REPLACEMENT_BOOK_ID && it.positionMs == 45_000L
                },
            )
        } finally {
            release.complete(Unit)
            lockScope.cancel()
        }
    }

    private fun assertParameters(speed: Float, pitch: Float, skipSilence: Boolean) {
        val parameters = PlaybackServiceTearDown.onMain { requireController().playbackParameters }
        assertEquals(speed, parameters.speed, 0.001f)
        assertEquals(pitch, parameters.pitch, 0.001f)
        assertEquals(skipSilence, serviceBoolean("skipSilenceEnabled"))
    }

    private fun setDetails(
        audio: File,
        bookId: String = BOOK_ID,
        chapterId: String = CHAPTER_ID,
    ) {
        FakeHolder.bookRepository.detailsToReturn = BookDetails(
            book = Book(bookId, BookSource.ABS_SERVER, "D12 Integrity", "Tester"),
            chapters = listOf(
                Chapter(
                    chapterId,
                    bookId,
                    BookSource.ABS_SERVER,
                    1,
                    "Chapter One",
                    "file://${audio.absolutePath}",
                    90_000,
                    startOffsetMs = 0,
                ),
            ),
        )
    }

    private fun startQueue(
        positionMs: Long,
        playWhenReady: Boolean,
        bookId: String = BOOK_ID,
        chapterId: String = CHAPTER_ID,
    ) {
        val restoresBefore = FakeHolder.playbackRepository.restoreCalls.size
        if (controller == null) controller = PlaybackServiceTearDown.connectController(context)
        val target = requireController()
        sendScope.launch {
            target.sendPlayBook(
                bookId,
                BookSource.ABS_SERVER,
                chapterId,
                positionMs,
                playWhenReady,
            )
        }
        try {
            PlaybackServiceTearDown.waitUntil {
                FakeHolder.playbackRepository.restoreCalls.size > restoresBefore
            }
        } catch (failure: Throwable) {
            throw AssertionError(
                "queue load did not finish: details=${FakeHolder.bookRepository.detailsCalls.size}, " +
                    "error=${FakeHolder.playbackErrorHolder.error.value}, " +
                    "service=${PlaybackService.latestInstance != null}",
                failure,
            )
        }
        PlaybackServiceTearDown.waitUntil {
            requireController().currentMediaItem?.mediaId == chapterId
        }
        if (playWhenReady) {
            PlaybackServiceTearDown.onMain { requireController().play() }
            PlaybackServiceTearDown.waitUntil { requireController().isPlaying }
        }
    }

    private fun stopAndReleaseController() {
        stopServiceWith(requireController())
    }

    private fun stopServiceWith(target: MediaController) {
        PlaybackServiceTearDown.onMain { target.pause() }
        sendScope.launch { target.sendStop() }
        PlaybackServiceTearDown.onMain { target.release() }
        if (controller === target) controller = null
        PlaybackServiceTearDown.waitUntil { PlaybackService.latestInstance == null }
    }

    private fun sendCommand(action: String, args: Bundle = Bundle.EMPTY) {
        val target = requireController()
        PlaybackServiceTearDown.onMain {
            target.sendCustomCommand(PlaybackCommands.sessionCommand(action), args)
        }
    }

    private fun requireController() = controller ?: error("controller is not connected")

    private fun invokeService(method: String, vararg args: Any) {
        PlaybackServiceTearDown.onMain {
            val service = PlaybackService.latestInstance ?: error("service is not running")
            val javaMethod = service.javaClass.methods.firstOrNull {
                it.name == method && it.parameterTypes.size == args.size
            } ?: service.javaClass.declaredMethods.first {
                it.name == method && it.parameterTypes.size == args.size
            }
            javaMethod.isAccessible = true
            javaMethod.invoke(service, *args)
        }
    }

    private fun <T> onMainNested(block: () -> T): T =
        if (Looper.myLooper() == Looper.getMainLooper()) block() else PlaybackServiceTearDown.onMain(block)

    private fun serviceBoolean(field: String): Boolean = onMainNested {
        val service = PlaybackService.latestInstance ?: return@onMainNested false
        service.javaClass.getDeclaredField(field).apply { isAccessible = true }.getBoolean(service)
    }

    private fun decoderGuard(): PausedDecoderGuard = onMainNested {
        val service = PlaybackService.latestInstance ?: error("service is not running")
        service.javaClass.getDeclaredField("pausedDecoderGuard").apply { isAccessible = true }
            .get(service) as PausedDecoderGuard
    }

    private fun wavBytes(seconds: Int): ByteArray {
        val sampleRate = 8_000
        val samples = sampleRate * seconds
        val dataSize = samples * 2
        val out = ByteArrayOutputStream()
        fun le32(value: Int) {
            out.write(value and 0xff)
            out.write((value shr 8) and 0xff)
            out.write((value shr 16) and 0xff)
            out.write((value shr 24) and 0xff)
        }
        fun le16(value: Int) {
            out.write(value and 0xff)
            out.write((value shr 8) and 0xff)
        }
        out.write("RIFF".toByteArray()); le32(36 + dataSize); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le32(16); le16(1); le16(1)
        le32(sampleRate); le32(sampleRate * 2); le16(2); le16(16)
        out.write("data".toByteArray()); le32(dataSize)
        repeat(samples) { le16(0) }
        return out.toByteArray()
    }

    data class ReportCall(
        val positionMs: Long,
        val positionEditedAtMs: Long? = null,
        val timeListenedSeconds: Long? = null,
    )

    class RecordingProgressReporter : ProgressReporter {
        val calls = CopyOnWriteArrayList<ReportCall>()
        lateinit var editFence: PlaybackPositionEditFence
        @Volatile var beforeRecord: (suspend () -> Unit)? = null

        override suspend fun report(
            bookId: String,
            chapterId: String,
            positionMs: Long,
            durationMs: Long,
            positionEditedAtMs: Long,
            timeListenedSeconds: Long?,
        ) {
            editFence.withWrite(bookId, positionEditedAtMs) {
                beforeRecord?.invoke()
                calls.add(ReportCall(positionMs, positionEditedAtMs, timeListenedSeconds))
            }
        }
    }

    private companion object {
        val sharedRecordingProgressReporter = RecordingProgressReporter()
        val sharedPositionEditFence = PlaybackPositionEditFence()
        const val BOOK_ID = "phase0-book"
        const val CHAPTER_ID = "phase0-chapter"
        const val REPLACEMENT_BOOK_ID = "phase0-replacement-book"
        const val REPLACEMENT_CHAPTER_ID = "phase0-replacement-chapter"
        const val COMMAND_START_TIMER = "org.readaloud.app.command.START_SLEEP_TIMER"
        const val COMMAND_CANCEL_TIMER = "org.readaloud.app.command.CANCEL_SLEEP_TIMER"
        const val COMMAND_UNDO_SLEEP = "org.readaloud.app.command.UNDO_SLEEP_REWIND"
        const val COMMAND_SHAKE_MODE = "org.readaloud.app.command.SET_SHAKE_MODE"
        const val COMMAND_SET_PITCH = "org.readaloud.app.command.SET_PITCH"
        const val COMMAND_SKIP_SILENCE = "org.readaloud.app.command.SET_SKIP_SILENCE"
        const val ARG_MINUTES = "arg_minutes"
        const val ARG_SHAKE_MODE = "arg_shake_mode"
        const val ARG_PITCH = "arg_pitch_semitones"
        const val ARG_ENABLED = "arg_enabled"
    }
}
