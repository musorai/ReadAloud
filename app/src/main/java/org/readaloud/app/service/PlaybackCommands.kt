// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.service

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import kotlinx.coroutines.guava.await
import org.readaloud.app.domain.model.BookSource

/**
 * The app-to-service control channel (review remediation plan F2.4, findings
 * H5/S4/A4): instead of `startForegroundService` and intent actions (which any
 * app could send), callers send the custom `PLAY_BOOK`/`STOP` session commands
 * through THEIR OWN connected MediaController. The session grants the commands
 * only to this app's own controllers (`PlaybackService.onConnect`); system UI
 * and Bluetooth keep the default commands.
 *
 * Senders with a controller use the [sendPlayBook]/[sendStop] extensions.
 * There is deliberately NO one-shot connection helper (F2 review finding 13):
 * a temporary controller released right after the send was the only binder
 * sometimes, killing the service mid-load. Callers without a live connection
 * await their own controller instead.
 */
object PlaybackCommands {

    const val COMMAND_PLAY_BOOK = "org.readaloud.app.command.PLAY_BOOK"
    const val COMMAND_STOP = "org.readaloud.app.command.STOP"
    /**
     * The libro.fm ephemeral sample (LIBROFM provider design 3, plan L1.7):
     * a single-item queue that bypasses real-book bookkeeping - no progress
     * rows, no Continue Listening, no session holder. The service accepts it
     * only from this app's own controllers (the same grant as PLAY_BOOK).
     */
    const val COMMAND_PLAY_PREVIEW = "org.readaloud.app.command.PLAY_PREVIEW"
    const val COMMAND_START_SLEEP_TIMER = "org.readaloud.app.command.START_SLEEP_TIMER"
    const val COMMAND_START_CHAPTER_SLEEP_TIMER = "org.readaloud.app.command.START_CHAPTER_SLEEP_TIMER"
    const val COMMAND_CANCEL_SLEEP_TIMER = "org.readaloud.app.command.CANCEL_SLEEP_TIMER"
    const val COMMAND_SET_SHAKE_MODE = "org.readaloud.app.command.SET_SHAKE_MODE"
    const val COMMAND_UNDO_SLEEP_REWIND = "org.readaloud.app.command.UNDO_SLEEP_REWIND"
    const val COMMAND_SET_PITCH = "org.readaloud.app.command.SET_PITCH"
    const val COMMAND_SET_SKIP_SILENCE = "org.readaloud.app.command.SET_SKIP_SILENCE"

    // Argument keys inside the per-call bundle of sendCustomCommand.
    const val ARG_BOOK_ID = "arg_book_id"
    const val ARG_SOURCE = "arg_source"
    const val ARG_CHAPTER_ID = "arg_chapter_id"
    const val ARG_POSITION_MS = "arg_position_ms"
    const val ARG_PLAY_WHEN_READY = "arg_play_when_ready"
    const val ARG_PREVIEW_TITLE = "arg_preview_title"
    const val ARG_PREVIEW_AUTHOR = "arg_preview_author"
    const val ARG_PREVIEW_URL = "arg_preview_url"
    const val ARG_PREVIEW_ARTWORK = "arg_preview_artwork"
    /** LI3.1 (LITRES_PROVIDER_DESIGN 3, the review's finding 6): the
     *  preview gains identity - source, book id, the per-book media id and
     *  the notification label. Replacement comes from `setMediaItem` (a
     *  new preview item replaces the old wholesale); the identity exists
     *  so queue rebuilds and restore paths can recognise previews. */
    const val ARG_PREVIEW_SOURCE = "arg_preview_source"
    const val ARG_PREVIEW_BOOK_ID = "arg_preview_book_id"
    const val ARG_PREVIEW_MEDIA_ID = "arg_preview_media_id"
    const val ARG_PREVIEW_LABEL = "arg_preview_label"
    const val ARG_MINUTES = "arg_minutes"
    const val ARG_SHAKE_MODE = "arg_shake_mode"
    const val ARG_PITCH_SEMITONES = "arg_pitch_semitones"
    const val ARG_ENABLED = "arg_enabled"

    fun sessionCommand(action: String): SessionCommand = SessionCommand(action, Bundle.EMPTY)

    fun playBookArgs(
        bookId: String,
        source: BookSource,
        chapterId: String?,
        positionMs: Long,
        playWhenReady: Boolean,
    ): Bundle = Bundle().apply {
        putString(ARG_BOOK_ID, bookId)
        putString(ARG_SOURCE, source.name)
        putString(ARG_CHAPTER_ID, chapterId)
        putLong(ARG_POSITION_MS, positionMs)
        putBoolean(ARG_PLAY_WHEN_READY, playWhenReady)
    }
}

/** Sends `PLAY_BOOK` through THIS controller (the caller's own connection). */
suspend fun MediaController.sendPlayBook(
    bookId: String,
    source: BookSource,
    chapterId: String? = null,
    positionMs: Long = -1L,
    playWhenReady: Boolean = true,
) {
    sendCustomCommand(
        PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_PLAY_BOOK),
        PlaybackCommands.playBookArgs(bookId, source, chapterId, positionMs, playWhenReady),
    ).await()
}

/** Sends `STOP` through THIS controller (the caller's own connection). */
suspend fun MediaController.sendStop() {
    sendCustomCommand(
        PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_STOP),
        Bundle.EMPTY,
    ).await()
}

private suspend fun MediaController.sendD12Command(action: String, args: Bundle = Bundle.EMPTY) {
    sendCustomCommand(PlaybackCommands.sessionCommand(action), args).await()
}

suspend fun MediaController.sendStartSleepTimer(minutes: Long) =
    sendD12Command(PlaybackCommands.COMMAND_START_SLEEP_TIMER, Bundle().apply {
        putLong(PlaybackCommands.ARG_MINUTES, minutes)
    })

suspend fun MediaController.sendStartChapterSleepTimer() =
    sendD12Command(PlaybackCommands.COMMAND_START_CHAPTER_SLEEP_TIMER)

suspend fun MediaController.sendCancelSleepTimer() =
    sendD12Command(PlaybackCommands.COMMAND_CANCEL_SLEEP_TIMER)

suspend fun MediaController.sendShakeMode(mode: ShakeMode) =
    sendD12Command(PlaybackCommands.COMMAND_SET_SHAKE_MODE, Bundle().apply {
        putString(PlaybackCommands.ARG_SHAKE_MODE, mode.name)
    })

suspend fun MediaController.sendUndoSleepRewind() =
    sendD12Command(PlaybackCommands.COMMAND_UNDO_SLEEP_REWIND)

suspend fun MediaController.sendPitch(semitones: Int) =
    sendD12Command(PlaybackCommands.COMMAND_SET_PITCH, Bundle().apply {
        putInt(PlaybackCommands.ARG_PITCH_SEMITONES, semitones)
    })

suspend fun MediaController.sendSkipSilence(enabled: Boolean) =
    sendD12Command(PlaybackCommands.COMMAND_SET_SKIP_SILENCE, Bundle().apply {
        putBoolean(PlaybackCommands.ARG_ENABLED, enabled)
    })

/** Sends `PLAY_PREVIEW` through THIS controller (the caller's own connection). */
suspend fun MediaController.sendPlayPreview(
    title: String,
    author: String,
    url: String,
    artworkUrl: String? = null,
    source: String = "LIBRO_FM",
    bookId: String = "",
    mediaId: String = "librofm-preview",
    label: String = "Sample",
): Boolean {
    return sendCustomCommand(
        PlaybackCommands.sessionCommand(PlaybackCommands.COMMAND_PLAY_PREVIEW),
        Bundle().apply {
            putString(PlaybackCommands.ARG_PREVIEW_TITLE, title)
            putString(PlaybackCommands.ARG_PREVIEW_AUTHOR, author)
            putString(PlaybackCommands.ARG_PREVIEW_URL, url)
            putString(PlaybackCommands.ARG_PREVIEW_ARTWORK, artworkUrl)
            putString(PlaybackCommands.ARG_PREVIEW_SOURCE, source)
            putString(PlaybackCommands.ARG_PREVIEW_BOOK_ID, bookId)
            putString(PlaybackCommands.ARG_PREVIEW_MEDIA_ID, mediaId)
            putString(PlaybackCommands.ARG_PREVIEW_LABEL, label)
        },
    ).await().resultCode == androidx.media3.session.SessionResult.RESULT_SUCCESS
}

