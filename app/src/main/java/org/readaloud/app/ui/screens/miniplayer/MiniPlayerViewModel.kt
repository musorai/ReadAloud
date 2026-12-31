// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.miniplayer

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.service.PlaybackErrorHolder
import org.readaloud.app.service.PlaybackService
import org.readaloud.app.service.PlaybackSessionHolder
import org.readaloud.app.service.sendPlayBook
import org.readaloud.app.util.catching
import javax.inject.Inject

/**
 * Shell-level mini-player state (activity-scoped, survives tab switches).
 *
 * Book identity (continue-listing removal design 4.5): while a session is
 * live it comes from the [PlaybackSessionHolder] - the session's book,
 * regardless of removal state (the position table's most-recent row would
 * flip to the second book the moment the session's book is removed). With no
 * live session the fallback is the most recent NON-removed position, so a
 * removed book is never resurrected into the mini-player. Live playback state
 * is polled from a MediaController connected to PlaybackService. When the
 * service queue is empty (e.g. fresh app start) and the user presses play,
 * the resolved book is restarted from ITS saved position - identity and
 * position from one source, no mix-ups.
 */
@HiltViewModel
class MiniPlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playbackRepository: PlaybackRepository,
    private val bookRepository: BookRepository,
    private val playbackSessionHolder: PlaybackSessionHolder,
    private val playbackErrorHolder: PlaybackErrorHolder,
) : ViewModel() {

    data class MiniPlayerState(
        val hasBook: Boolean = false,
        val bookId: String? = null,
        val source: BookSource? = null,
        val title: String = "",
        val coverUrl: String? = null,
        val isPlaying: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        /** The service's classified error (F2.3); null once recovered/cleared. */
        val errorKind: PlaybackErrorHolder.Kind? = null,
    )

    private val _state = MutableStateFlow(MiniPlayerState())
    val state: StateFlow<MiniPlayerState> = _state.asStateFlow()

    private var controller: MediaController? = null

    /**
     * Completes with the controller when the connection resolves (null when
     * it failed). The mini-player's PLAY_BOOK sends await THIS instead of
     * opening a one-shot connection (F2 review finding 13): a one-shot
     * released its controller as soon as the command resolved - before
     * loadAndPlay finished - and when it was the only binder the service died
     * and the load was cancelled.
     */
    private val controllerDeferred = kotlinx.coroutines.CompletableDeferred<MediaController?>()
    private var pollJob: Job? = null

    init {
        viewModelScope.launch {
            kotlinx.coroutines.flow
                .combine(playbackSessionHolder.current, playbackRepository.observeAllPositions()) { session, positions ->
                    if (session != null) {
                        // Live session: the session's book, even if removed
                        // (design 4.4: removing the playing book does not
                        // stop it, and the mini-player keeps showing it).
                        session.bookId to session.source
                    } else {
                        // Fallback: the most recent NON-removed position.
                        positions.filter { it.removedAt == null }
                            .maxByOrNull { it.updatedAt }
                            ?.let { it.bookId to it.bookSource }
                    }
                }
                .collect { resolved ->
                    if (resolved == null) {
                        _state.update { MiniPlayerState() }
                    } else {
                        val (bookId, source) = resolved
                        val book = bookRepository.getCachedBook(bookId, source)
                        _state.update {
                            it.copy(
                                hasBook = true,
                                bookId = bookId,
                                source = source,
                                title = book?.title.orEmpty(),
                                coverUrl = book?.coverUrl,
                            )
                        }
                    }
                }
        }
        viewModelScope.launch {
            val c = catching {
                val token = SessionToken(context, android.content.ComponentName(context, PlaybackService::class.java))
                MediaController.Builder(context, token).buildAsync().await()
            }.getOrNull()
            controller = c
            controllerDeferred.complete(c)
            if (c != null) {
                startPositionPolling()
            }
        }
        // F2.3: the mini-player mirrors the service's classified error (the
        // banner with Retry also lives on the player screen).
        viewModelScope.launch {
            playbackErrorHolder.error.collect { error ->
                _state.update { it.copy(errorKind = error?.kind) }
            }
        }
    }

    private fun startPositionPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (true) {
                delay(POLL_MS)
                val c = controller ?: break
                if (_state.value.hasBook) {
                    _state.update {
                        it.copy(
                            isPlaying = c.isPlaying,
                            positionMs = c.currentPosition.coerceAtLeast(0),
                            durationMs = c.duration.coerceAtLeast(0),
                        )
                    }
                }
            }
        }
    }

    /** The connected controller, awaiting the connection if it is not up yet (finding 13). */
    private suspend fun connectedController(): MediaController? =
        controller ?: controllerDeferred.await()

    fun onPlayPause() {
        val state = _state.value
        val bookId = state.bookId ?: return
        val source = state.source ?: return
        // The send awaits OUR connection (finding 13): no one-shot connection
        // whose release could kill the service mid-load.
        viewModelScope.launch {
            val c = connectedController()
            val pos = playbackRepository.getPosition(bookId, source)
            if (c == null || c.mediaItemCount == 0) {
                // No queue (fresh start): restart the resolved book from ITS
                // saved position - identity and position from the same source
                // (design 4.5: no identity/position mix-ups). Starting
                // playback restores a removed book at the play-start choke
                // point (design 4.4).
                if (c != null) {
                    catching {
                        c.sendPlayBook(
                            bookId = bookId,
                            source = source,
                            chapterId = pos?.chapterId,
                            positionMs = pos?.positionMs ?: -1L,
                        )
                    }
                }
                // A controller that never connected cannot deliver the
                // request; the next tap retries (the deferred is complete).
                return@launch
            }
            if (c.isPlaying) c.pause() else c.play()
        }
    }

    /**
     * Retry (F2.3 banner action; F2 review finding 5): NETWORK/SERVER
     * re-prepare the paused queue; AUTH or an errored book that is not the
     * playing one gets a fresh PLAY_BOOK at its saved position.
     */
    fun onRetry() {
        val error = playbackErrorHolder.error.value
        playbackErrorHolder.clear()
        _state.update { it.copy(errorKind = null) }
        viewModelScope.launch {
            val c = connectedController()
            if (c != null && c.mediaItemCount > 0) {
                val currentBookId = c.currentMediaItem?.mediaMetadata?.extras
                    ?.getString(PlaybackService.EXTRA_TAG_BOOK_ID)
                val needsFreshResolve = error != null &&
                    (error.kind == PlaybackErrorHolder.Kind.AUTH ||
                        (error.bookId != null && error.bookId != currentBookId))
                if (needsFreshResolve && error?.bookId != null && error.source != null) {
                    val saved = playbackRepository.getPosition(error.bookId, error.source)
                    catching {
                        c.sendPlayBook(
                            bookId = error.bookId,
                            source = error.source,
                            chapterId = saved?.chapterId,
                            positionMs = saved?.positionMs ?: -1L,
                        )
                    }
                } else {
                    // The position survived the pause: prepare and play.
                    catching {
                        c.prepare()
                        c.play()
                    }
                }
            } else if (error?.bookId != null && error.source != null) {
                // Nothing loaded: restart the errored book via the deferred
                // connection - never a one-shot (finding 13).
                val c = connectedController() ?: return@launch
                val pos = playbackRepository.getPosition(error.bookId, error.source)
                catching {
                    c.sendPlayBook(
                        bookId = error.bookId,
                        source = error.source,
                        chapterId = pos?.chapterId,
                        positionMs = pos?.positionMs ?: -1L,
                    )
                }
            }
        }
    }

    override fun onCleared() {
        pollJob?.cancel()
        controller?.release()
        controller = null
        super.onCleared()
    }

    private companion object {
        const val POLL_MS = 500L
    }
}