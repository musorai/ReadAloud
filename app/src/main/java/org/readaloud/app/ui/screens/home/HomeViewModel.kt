package org.readaloud.app.ui.screens.home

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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.model.Shelf
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.domain.model.ShelfState
import org.readaloud.app.domain.model.ShelfType
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.service.PlaybackService
import java.util.Locale
import javax.inject.Inject

/**
 * Home tab state: hero card (current/last-played book with lock-screen-style
 * controls), continue-listening list, and new releases for the preferred source.
 *
 * Playback state comes from a MediaController connected to PlaybackService -
 * the same single source of truth the player and mini-player use.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bookRepository: BookRepository,
    private val playbackRepository: PlaybackRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    data class HomeUiState(
        val heroBook: Book? = null,
        val heroPosition: PlaybackPosition? = null,
        val heroChapterIndex: Int? = null,
        val heroChapterCount: Int = 0,
        val isPlaying: Boolean = false,
        val heroPositionMs: Long = 0,
        val heroDurationMs: Long = 0,
        val connected: Boolean = false,
        val skipIntervalSeconds: Int = 30,
        val continueItems: List<ContinueItem> = emptyList(),
        val newReleases: List<Book> = emptyList(),
        val newReleasesLoading: Boolean = true,
        val newReleasesError: Boolean = false,
        /** Shelf-based Home lanes (Phase 11). Derived from continueItems and
         *  newReleases; the hero card is gone and the mini-player is the control
         *  surface for the current book. */
        val shelves: List<Shelf> = emptyList(),
    )

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private var controller: MediaController? = null
    private var pollJob: Job? = null

    init {
        viewModelScope.launch {
            playbackRepository.observeAllPositions().collect { positions ->
                val latest = positions.maxByOrNull { it.updatedAt }
                refreshHero(latest)
            }
        }
        viewModelScope.launch {
            playbackRepository.observeContinueListening().collect { items ->
                _uiState.update { it.copy(continueItems = items) }
                recomputeShelves()
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(skipIntervalSeconds = settings.skipIntervalSeconds) }
                loadNewReleases(settings.preferredSource)
            }
        }
        connectController()
    }

    private suspend fun refreshHero(latest: PlaybackPosition?) {
        if (latest == null) {
            _uiState.update {
                it.copy(heroBook = null, heroPosition = null, heroChapterIndex = null, heroChapterCount = 0)
            }
            return
        }
        val details = bookRepository.getCachedDetails(latest.bookId, latest.bookSource)
        val chapterIndex = details?.chapters?.indexOfFirst { it.id == latest.chapterId } ?: -1
        _uiState.update {
            it.copy(
                heroBook = details?.book,
                heroPosition = latest,
                heroChapterIndex = if (chapterIndex >= 0) chapterIndex else null,
                heroChapterCount = details?.chapters?.size ?: 0,
            )
        }
    }

    private fun connectController() {
        viewModelScope.launch {
            runCatching {
                val token = SessionToken(context, android.content.ComponentName(context, PlaybackService::class.java))
                MediaController.Builder(context, token).buildAsync().await()
            }.onSuccess { c ->
                controller = c
                _uiState.update { it.copy(connected = true) }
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
                _uiState.update {
                    it.copy(
                        isPlaying = c.isPlaying,
                        heroPositionMs = c.currentPosition.coerceAtLeast(0),
                        heroDurationMs = c.duration.coerceAtLeast(0),
                    )
                }
            }
        }
    }

    private var lastNewReleasesSource: SourcePreference? = null

    private suspend fun loadNewReleases(preference: SourcePreference) {
        if (preference == lastNewReleasesSource &&
            !_uiState.value.newReleasesLoading &&
            !_uiState.value.newReleasesError
        ) {
            return
        }
        lastNewReleasesSource = preference
        _uiState.update { it.copy(newReleasesLoading = true) }
        recomputeShelves()
        val settings = settingsRepository.settings.first()
        val autoResolved =
            if (Locale.getDefault().language == "ru") BookSource.AKNINGA else BookSource.LIBRIVOX
        val source = when (preference) {
            SourcePreference.LIBRIVOX -> BookSource.LIBRIVOX
            SourcePreference.AKNINGA -> BookSource.AKNINGA
            // Server feed only when configured; otherwise the AUTO rule applies.
            SourcePreference.ABS_SERVER ->
                if (settings.absUrl.isNotBlank()) BookSource.ABS_SERVER else autoResolved
            SourcePreference.AUTO -> autoResolved
        }
        runCatching { bookRepository.getNewReleases(source) }
            .onSuccess { books ->
                _uiState.update { it.copy(newReleases = books, newReleasesLoading = false, newReleasesError = false) }
            }
            .onFailure {
                _uiState.update { it.copy(newReleasesLoading = false, newReleasesError = true) }
            }
        recomputeShelves()
    }

    /**
     * Rebuild the Home lanes from the current continue list and new-releases feed.
     * Phase 11 ships Continue Listening and Recently Available; the series,
     * following, recommendation, and saved-search lanes arrive with their phases.
     * Each lane carries independent state so one failed remote lane never hides the
     * others (product doc section 3.4).
     */
    private fun recomputeShelves() {
        _uiState.update { s ->
            val shelves = buildList {
                if (s.continueItems.isNotEmpty()) {
                    add(
                        Shelf(
                            type = ShelfType.CONTINUE_LISTENING,
                            items = s.continueItems.map { ci ->
                                ShelfItem(
                                    book = ci.book,
                                    progressFraction = ci.progressFraction,
                                    isResume = true,
                                )
                            },
                            state = ShelfState.SUCCESS,
                        ),
                    )
                }
                val recentState = when {
                    s.newReleases.isNotEmpty() -> ShelfState.SUCCESS
                    s.newReleasesError -> ShelfState.ERROR
                    s.newReleasesLoading -> ShelfState.LOADING
                    else -> ShelfState.EMPTY
                }
                // Show the lane while loading/errored/empty too, so its state is
                // visible and retryable; hide only a genuinely empty success.
                if (s.newReleases.isNotEmpty() || s.newReleasesLoading || s.newReleasesError) {
                    add(
                        Shelf(
                            type = ShelfType.RECENTLY_AVAILABLE,
                            items = s.newReleases.map { ShelfItem(book = it) },
                            state = recentState,
                        ),
                    )
                }
            }
            s.copy(shelves = shelves)
        }
    }

    fun onRetryNewReleases() {
        viewModelScope.launch {
            loadNewReleases(settingsRepository.settings.first().preferredSource)
        }
    }

    // --- Hero controls ---

    fun onPlayPause() {
        val state = _uiState.value
        val book = state.heroBook ?: return
        val c = controller
        if (c == null || c.mediaItemCount == 0) {
            val pos = state.heroPosition
            PlaybackService.startPlayback(
                context = context,
                bookId = book.id,
                source = book.source,
                chapterId = pos?.chapterId,
                startPositionMs = pos?.positionMs ?: -1L,
            )
            return
        }
        if (c.isPlaying) c.pause() else c.play()
    }

    fun onSeek(positionMs: Long) {
        controller?.seekTo(positionMs.coerceAtLeast(0))
    }

    fun onSkipBack() {
        val c = controller ?: return
        val target = (c.currentPosition - _uiState.value.skipIntervalSeconds * 1000L).coerceAtLeast(0)
        c.seekTo(target)
    }

    fun onSkipForward() {
        val c = controller ?: return
        val interval = _uiState.value.skipIntervalSeconds * 1000L
        val target = c.currentPosition + interval
        c.seekTo(if (c.duration > 0) target.coerceAtMost(c.duration) else target)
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