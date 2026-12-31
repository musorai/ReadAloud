// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.player

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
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
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.service.PlaybackErrorHolder
import org.readaloud.app.service.PlaybackService
import org.readaloud.app.service.sendPlayBook
import org.readaloud.app.util.catching
import javax.inject.Inject

data class PlayerChapter(
    val index: Int,
    val title: String?,
    val durationMs: Long?,
)

/** Error kinds mapped to localized strings in the UI. */
enum class PlayerErrorKind { SERVER, NETWORK, NO_AUDIO, GENERIC }

data class PlayerUiState(
    val isConnected: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val currentPositionMs: Long = 0,
    val durationMs: Long = 0,
    val chapterIndex: Int = 0,
    val chapterCount: Int = 0,
    val chapterTitle: String = "",
    val bookTitle: String = "",
    val author: String = "",
    val artworkUrl: String? = null,
    val speed: Float = 1.0f,
    val skipIntervalSeconds: Int = 30,
    val errorKind: PlayerErrorKind? = null,
    val chapters: List<PlayerChapter> = emptyList(),
)

internal fun playerSourceFromStored(value: String?): BookSource? =
    value?.let { BookSource.fromStoredOrNull(it) }

@HiltViewModel
class PlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playbackRepository: PlaybackRepository,
    private val settingsRepository: SettingsRepository,
    private val playbackErrorHolder: PlaybackErrorHolder,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val routeBookId: String = savedStateHandle["bookId"] ?: ""
    private val routeSource: BookSource = playerSourceFromStored(savedStateHandle["source"])
        ?: error("Unknown player source")

    /**
     * The Player route carries the request (F2.4): book id and source are in
     * the path; the optional `play` flag marks an EXPLICIT play request with
     * chapter/position, sent through our controller after it connects. A
     * route without the flag (mini-player open) only shows the live session
     * and restores the last book on a cold open - paused (Task 3.6).
     */
    private val routeChapterId: String? =
        savedStateHandle.get<String>("chapterId")?.takeIf { it.isNotBlank() }
    private val routePositionMs: Long = savedStateHandle.get<Long>("positionMs") ?: -1L
    private val resumeRecording: Boolean = savedStateHandle["resumeRecording"] ?: false
    private val routeHasRequest: Boolean = savedStateHandle.get<Boolean>("play") ?: false

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private var controller: MediaController? = null
    private var positionPollJob: Job? = null
    private var settingsJob: Job? = null

    private val controllerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            refreshFromPlayer()
        }
        // Raw controller errors are NOT mapped into the banner here: the
        // service classifies and publishes the errors it actually surfaces
        // (F2.3), and this ViewModel observes playbackErrorHolder below. A raw
        // error the service recovered from (a skipped chapter) must not blink
        // an error at the user.
    }

    init {
        viewModelScope.launch {
            val token = SessionToken(context, android.content.ComponentName(context, PlaybackService::class.java))
            val built = MediaController.Builder(context, token).buildAsync()
            val c = built.await()
            controller = c
            c.addListener(controllerListener)
            _uiState.update { it.copy(isConnected = true) }

            // Once per back-stack entry: the flag survives process death in the
            // SavedStateHandle, so a recreated screen never re-sends the
            // request or re-restores the last book (F2.4).
            val consumed = savedStateHandle.get<Boolean>(KEY_REQUEST_CONSUMED) ?: false
            if (!consumed) {
                savedStateHandle[KEY_REQUEST_CONSUMED] = true
                when {
                    routeHasRequest -> catching {
                        val savedPosition = if (resumeRecording) {
                            playbackRepository.getPosition(routeBookId, routeSource)
                        } else {
                            null
                        }
                        c.sendPlayBook(
                            bookId = routeBookId,
                            source = routeSource,
                            chapterId = savedPosition?.chapterId ?: routeChapterId,
                            positionMs = savedPosition?.positionMs ?: routePositionMs,
                        )
                    }

                    c.mediaItemCount == 0 -> restoreLastBook(c)
                }
            }
            refreshFromPlayer()
        }

        // F2.3: the service's classified error is the single error source;
        // a null emission means the service recovered (playback progressing).
        viewModelScope.launch {
            playbackErrorHolder.error.collect { error ->
                // An unavailable recording belongs to the failed request. Reopening
                // the previous queue from the mini-player must still work.
                val applicable = error?.takeUnless {
                    it.kind == PlaybackErrorHolder.Kind.NO_AUDIO &&
                        (!routeHasRequest || it.bookId != routeBookId || it.source != routeSource)
                }
                _uiState.update {
                    it.copy(errorKind = applicable?.let { e -> errorKindOf(e.kind) })
                }
            }
        }

        settingsJob = viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(skipIntervalSeconds = settings.skipIntervalSeconds) }
                val c = controller
                if (c != null && _uiState.value.speed != settings.playbackSpeed && !c.isPlaying) {
                    // Apply default speed when nothing is playing
                    catching { c.setPlaybackSpeed(settings.playbackSpeed) }
                }
            }
        }
    }

    /**
     * Cold open with no request (Task 3.6): restore the ONE most-recent book,
     * PAUSED. A removed book is never the restore target, and there is NO
     * fall-through to an older book the listener did not pick (design 4.5,
     * continue-listing plan R2.4; pinned by MiniPlayerE2ETest).
     */
    private suspend fun restoreLastBook(c: MediaController) {
        val last = playbackRepository.getMostRecentPosition() ?: return
        if (last.removedAt != null) return
        catching {
            c.sendPlayBook(
                bookId = last.bookId,
                source = last.bookSource,
                chapterId = last.chapterId,
                positionMs = last.positionMs,
                playWhenReady = false,
            )
        }
    }

    private fun errorKindOf(kind: PlaybackErrorHolder.Kind): PlayerErrorKind = when (kind) {
        PlaybackErrorHolder.Kind.NETWORK -> PlayerErrorKind.NETWORK
        PlaybackErrorHolder.Kind.NO_AUDIO -> PlayerErrorKind.NO_AUDIO
        PlaybackErrorHolder.Kind.AUTH, PlaybackErrorHolder.Kind.SERVER -> PlayerErrorKind.SERVER
        PlaybackErrorHolder.Kind.CONTENT, PlaybackErrorHolder.Kind.GENERIC -> PlayerErrorKind.GENERIC
    }

    private fun refreshFromPlayer() {
        val c = controller ?: return
        val currentIndex = c.currentMediaItemIndex.coerceAtLeast(0)
        val currentItem = c.currentMediaItem
        val chapters = (0 until c.mediaItemCount).map { index ->
            val item = c.getMediaItemAt(index)
            PlayerChapter(
                index = index,
                title = item.mediaMetadata.title?.toString(),
                durationMs = null, // per-item duration is not carried on MediaItems
            )
        }
        _uiState.update {
            it.copy(
                isPlaying = c.isPlaying,
                isBuffering = c.playbackState == Player.STATE_BUFFERING,
                currentPositionMs = c.currentPosition.coerceAtLeast(0),
                durationMs = c.duration.coerceAtLeast(0),
                chapterIndex = currentIndex,
                chapterCount = c.mediaItemCount,
                chapterTitle = currentItem?.mediaMetadata?.title?.toString() ?: "",
                bookTitle = currentItem?.mediaMetadata?.albumTitle?.toString() ?: "",
                author = currentItem?.mediaMetadata?.artist?.toString() ?: "",
                artworkUrl = currentItem?.mediaMetadata?.artworkUri?.toString(),
                speed = c.playbackParameters.speed,
                chapters = chapters,
            )
        }
    }

    // --- Commands (Phase 7 E2E targets these via test tags) ---

    fun onPlayPauseClick() {
        val c = controller ?: return
        _uiState.update { it.copy(errorKind = null) }
        if (c.isPlaying) c.pause() else c.play()
    }

    /**
     * Retry (F2.3 banner action; F2 review finding 5): dispatched on the
     * error's KIND and book. NETWORK/SERVER keep the paused queue (the
     * position survived) and re-prepare it; AUTH re-resolves with PLAY_BOOK;
     * a bookId that differs from the playing item always sends PLAY_BOOK for
     * the errored book at its saved position. The holder is cleared HERE so a
     * failed retry can re-publish.
     */
    fun onRetryClick() {
        val c = controller ?: return
        val error = playbackErrorHolder.error.value
        playbackErrorHolder.clear()
        _uiState.update { it.copy(errorKind = null) }
        viewModelScope.launch {
            val currentBookId = c.currentMediaItem?.mediaMetadata?.extras
                ?.getString(PlaybackService.EXTRA_TAG_BOOK_ID)
            val needsFreshResolve = error != null &&
                (error.kind == PlaybackErrorHolder.Kind.AUTH ||
                    error.kind == PlaybackErrorHolder.Kind.NO_AUDIO ||
                    (error.bookId != null && error.bookId != currentBookId))
            if (needsFreshResolve) {
                val bookId = error?.bookId ?: return@launch
                val source = error.source ?: return@launch
                val saved = playbackRepository.getPosition(bookId, source)
                catching {
                    c.sendPlayBook(
                        bookId = bookId,
                        source = source,
                        chapterId = saved?.chapterId,
                        positionMs = saved?.positionMs ?: -1L,
                    )
                }
            } else if (c.mediaItemCount > 0) {
                // The position survived the pause: prepare and play.
                catching {
                    c.prepare()
                    c.play()
                }
            }
        }
    }

    fun onSkipBackClick() {
        val c = controller ?: return
        val target = (c.currentPosition - _uiState.value.skipIntervalSeconds * 1000).coerceAtLeast(0)
        c.seekTo(target)
    }

    fun onSkipForwardClick() {
        val c = controller ?: return
        val target = c.currentPosition + _uiState.value.skipIntervalSeconds * 1000
        c.seekTo(target.coerceAtMost(if (c.duration > 0) c.duration else target))
    }

    fun onSeek(positionMs: Long) {
        controller?.seekTo(positionMs.coerceAtLeast(0))
    }

    fun onSpeedSelected(speed: Float) {
        val c = controller ?: return
        catching { c.setPlaybackSpeed(speed) }
        viewModelScope.launch { settingsRepository.setPlaybackSpeed(speed) }
        _uiState.update { it.copy(speed = speed) }
    }

    fun onChapterSelected(index: Int) {
        val c = controller ?: return
        c.seekTo(index, 0)
        if (!_uiState.value.isPlaying) c.play()
    }

    override fun onCleared() {
        positionPollJob?.cancel()
        settingsJob?.cancel()
        controller?.release()
        controller = null
        super.onCleared()
    }

    /** Called from the UI while the player is visible to keep the position fresh. */
    fun startPositionPolling() {
        if (positionPollJob != null) return
        positionPollJob = viewModelScope.launch {
            while (true) {
                delay(500)
                refreshFromPlayer()
            }
        }
    }

    fun stopPositionPolling() {
        positionPollJob?.cancel()
        positionPollJob = null
    }

    private companion object {
        const val KEY_REQUEST_CONSUMED = "play_request_consumed"
    }
}
