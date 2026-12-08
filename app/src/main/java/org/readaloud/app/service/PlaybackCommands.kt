package org.readaloud.app.service

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import kotlinx.coroutines.guava.await
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.util.catching

/**
 * The app-to-service control channel (review remediation plan F2.4, findings
 * H5/S4/A4): instead of `startForegroundService` and intent actions (which any
 * app could send), callers send the custom `PLAY_BOOK`/`STOP` session commands
 * through THEIR OWN connected MediaController. The session grants the commands
 * only to this app's own controllers (`PlaybackService.onConnect`); system UI
 * and Bluetooth keep the default commands.
 *
 * Senders with a controller use the [sendPlayBook]/[sendStop] extensions.
 * [sendOneShotPlayBook]/[sendOneShotStop] connect a temporary controller for
 * callers that hold none (tests, teardown scripts).
 */
object PlaybackCommands {

    const val COMMAND_PLAY_BOOK = "org.readaloud.app.command.PLAY_BOOK"
    const val COMMAND_STOP = "org.readaloud.app.command.STOP"

    // Argument keys inside the per-call bundle of sendCustomCommand.
    const val ARG_BOOK_ID = "arg_book_id"
    const val ARG_SOURCE = "arg_source"
    const val ARG_CHAPTER_ID = "arg_chapter_id"
    const val ARG_POSITION_MS = "arg_position_ms"
    const val ARG_PLAY_WHEN_READY = "arg_play_when_ready"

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

/**
 * One-shot send for callers that hold no controller: connects a temporary
 * controller, sends, releases. The command resolves only after the service
 * handled it, so releasing afterwards is safe. Failures (no session, service
 * not startable) return null instead of throwing.
 */
suspend fun sendOneShotPlayBook(
    context: Context,
    bookId: String,
    source: BookSource,
    chapterId: String? = null,
    positionMs: Long = -1L,
    playWhenReady: Boolean = true,
) {
    catching {
        val controller = connectCommandController(context)
        try {
            controller.sendPlayBook(bookId, source, chapterId, positionMs, playWhenReady)
        } finally {
            controller.release()
        }
    }
}

/** One-shot `STOP`; see [sendOneShotPlayBook]. */
suspend fun sendOneShotStop(context: Context) {
    catching {
        val controller = connectCommandController(context)
        try {
            controller.sendStop()
        } finally {
            controller.release()
        }
    }
}

private suspend fun connectCommandController(context: Context): MediaController {
    val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
    return MediaController.Builder(context, token).buildAsync().await()
}
