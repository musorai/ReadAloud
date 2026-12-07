package org.readaloud.app.ui.screens.player

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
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
import org.readaloud.app.service.PlaybackService
import javax.inject.Inject

data class PlayerChapter(
    val index: Int,
    val title: String?,
    val durationMs: Long?,
)

/** Error kinds mapped to localized strings in the UI. */
enum class PlayerErrorKind { SERVER, NETWORK, GENERIC }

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

@HiltViewModel
class PlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playbackRepository: PlaybackRepository,
    private val settingsRepository: SettingsRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val routeBookId: String = savedStateHandle["bookId"] ?: ""
    private val routeSource: BookSource = runCatching {
        BookSource.valueOf(savedStateHandle["source"] ?: "")
    }.getOrDefault(BookSource.LIBRIVOX)

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private var controller: MediaController? = null
    private var positionPollJob: Job? = null
    private var settingsJob: Job? = null

    private val controllerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            refreshFromPlayer()
        }

        override fun onPlayerError(error: PlaybackException) {
            _uiState.update {
                it.copy(
                    errorKind = when (error.errorCode) {
                        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> PlayerErrorKind.SERVER
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> PlayerErrorKind.NETWORK
                        else -> PlayerErrorKind.GENERIC
                    }
                )
            }
        }
    }

    init {
        viewModelScope.launch {
            val token = SessionToken(context, android.content.ComponentName(context, PlaybackService::class.java))
            val built = MediaController.Builder(context, token).buildAsync()
            val c = built.await()
            controller = c
            c.addListener(controllerListener)
            _uiState.update { it.copy(isConnected = true) }

            if (c.mediaItemCount == 0) {
                // Cold open with no active session: restore last-played book (Task 3.6)
                restoreLastBook()
            }
            refreshFromPlayer()
        }

        settingsJob = viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(skipIntervalSeconds = settings.skipIntervalSeconds) }
                val c = controller
                if (c != null && _uiState.value.speed != settings.playbackSpeed && !c.isPlaying) {
                    // Apply default speed when nothing is playing
                    runCatching { c.setPlaybackSpeed(settings.playbackSpeed) }
                }
            }
        }
    }

    private fun restoreLastBook() {
        viewModelScope.launch {
            // Continue-listing removal design 4.5: cold open takes identity and
            // position from the ONE most-recent row, and a removed book is
            // never the restore target. When that row is removed (or there is
            // none), NOTHING is restored - the app does not fall through to the
            // second-most-recent book, which the listener did not pick (the
            // mini-player fallback keeps showing the most recent ACTIVE book,
            // but auto-play only ever resumes the listener's actual last one).
            val last = playbackRepository.getMostRecentPosition()
            if (last == null || last.removedAt != null) return@launch
            PlaybackService.startPlayback(
                context = context,
                bookId = last.bookId,
                source = last.bookSource,
                chapterId = last.chapterId,
                startPositionMs = last.positionMs,
            )
        }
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
        runCatching { c.setPlaybackSpeed(speed) }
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

}