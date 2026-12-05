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
import org.readaloud.app.service.PlaybackService
import javax.inject.Inject

/**
 * Shell-level mini-player state (activity-scoped, survives tab switches).
 *
 * Book identity comes from the most recent saved position; live playback state
 * is polled from a MediaController connected to PlaybackService. When the
 * service queue is empty (e.g. fresh app start) and the user presses play,
 * the last book is restarted from its saved position.
 */
@HiltViewModel
class MiniPlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playbackRepository: PlaybackRepository,
    private val bookRepository: BookRepository,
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
    )

    private val _state = MutableStateFlow(MiniPlayerState())
    val state: StateFlow<MiniPlayerState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var pollJob: Job? = null

    init {
        viewModelScope.launch {
            playbackRepository.observeAllPositions().collect { positions ->
                val latest = positions.maxByOrNull { it.updatedAt }
                if (latest == null) {
                    _state.update { MiniPlayerState() }
                } else {
                    val book = bookRepository.getCachedBook(latest.bookId, latest.bookSource)
                    _state.update {
                        it.copy(
                            hasBook = true,
                            bookId = latest.bookId,
                            source = latest.bookSource,
                            title = book?.title.orEmpty(),
                            coverUrl = book?.coverUrl,
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            runCatching {
                val token = SessionToken(context, android.content.ComponentName(context, PlaybackService::class.java))
                MediaController.Builder(context, token).buildAsync().await()
            }.onSuccess { c ->
                controller = c
                startPositionPolling()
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

    fun onPlayPause() {
        val state = _state.value
        val bookId = state.bookId ?: return
        val source = state.source ?: return
        val c = controller
        if (c == null || c.mediaItemCount == 0) {
            // No queue (fresh start): restart the last book from its position
            viewModelScope.launch {
                val pos = playbackRepository.getMostRecentPosition()
                PlaybackService.startPlayback(
                    context = context,
                    bookId = bookId,
                    source = source,
                    chapterId = pos?.chapterId,
                    startPositionMs = pos?.positionMs ?: -1L,
                )
            }
            return
        }
        if (c.isPlaying) c.pause() else c.play()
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