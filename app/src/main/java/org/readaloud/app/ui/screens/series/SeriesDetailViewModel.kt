package org.readaloud.app.ui.screens.series

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.net.URLDecoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.SeriesGaps
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SeriesRepository
import javax.inject.Inject

/** One row of the series page: a membership with its own state, never merged. */
data class SeriesRow(
    val book: Book,
    val positionLabel: String?,
    val progressFraction: Float?,
    val isFinished: Boolean,
    val readElsewhere: Boolean,
)

data class SeriesDetailUiState(
    val loading: Boolean = true,
    val rows: List<SeriesRow> = emptyList(),
    val isFollowed: Boolean = false,
    /** Whole-number instalments evidenced as missing between known ones. */
    val missingVolumes: List<Int> = emptyList(),
    val unsupported: Boolean = false,
)

/**
 * Phase 13 (plan Task 13.3): the series detail page. Ordered books come from
 * the source's own series filter; completion is per-recording playback state;
 * "read elsewhere" is work-level state (reversible, never playback progress);
 * missing instalments are only reported when whole-number labels evidence a
 * gap, and Find Book is an explicit search, never an invented record.
 */
@HiltViewModel
class SeriesDetailViewModel @Inject constructor(
    private val entitySearchRepository: EntitySearchRepository,
    private val followRepository: FollowRepository,
    private val playbackRepository: PlaybackRepository,
    private val seriesRepository: SeriesRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val source: BookSource = runCatching { BookSource.valueOf(savedStateHandle["source"] ?: "") }
        .getOrDefault(BookSource.ABS_SERVER)
    val seriesId: String = decode(savedStateHandle["seriesId"])
    val seriesName: String = decode(savedStateHandle["seriesName"])

    private val _uiState = MutableStateFlow(SeriesDetailUiState())
    val uiState: StateFlow<SeriesDetailUiState> = _uiState.asStateFlow()

    private val booksFlow = kotlinx.coroutines.flow.MutableStateFlow<List<Book>>(emptyList())

    init {
        if (!entitySearchRepository.supports(source)) {
            _uiState.update { it.copy(loading = false, unsupported = true) }
        } else {
            viewModelScope.launch {
                val fetched = entitySearchRepository.booksFor(
                    EntityRefTarget(EntityPageKind.SERIES, source, seriesId, seriesName),
                )
                booksFlow.value = fetched
            }
        }
        viewModelScope.launch {
            combine(
                booksFlow,
                playbackRepository.observeContinueListening(includeFinished = true),
                seriesRepository.observeWorkStates(),
                followRepository.observeFollows(),
            ) { books, continueItems, workStates, follows ->
                val byKey = continueItems.associateBy { "${it.book.source.name}:${it.book.id}" }
                val workKeys = workStates.filter { it.readElsewhere }.map { it.workKey }.toSet()
                _uiState.update { state ->
                    state.copy(
                        loading = false,
                        rows = books.map { book ->
                            val item = byKey["${book.source.name}:${book.id}"]
                            SeriesRow(
                                book = book,
                                positionLabel = book.seriesPosition,
                                progressFraction = item?.progressFraction,
                                isFinished = item?.isFinished == true,
                                readElsewhere = workKeyFor(book) in workKeys,
                            )
                        },
                        missingVolumes = SeriesGaps.missingVolumes(books.map { it.seriesPosition }),
                        // (rows/positions above are per-recording state; the
                        // work-level mark stays in its own column)
                        isFollowed = follows.any {
                            it.type == org.readaloud.app.domain.model.FollowEntityType.SERIES &&
                                it.source == source &&
                                it.externalId == seriesId
                        },
                    )
                }
            }
                // The transform applies the state; collect must actually start it.
                .collect { }
        }
    }

    fun toggleFollow() {
        val followed = _uiState.value.isFollowed
        viewModelScope.launch {
            if (followed) {
                followRepository.unfollow(
                    org.readaloud.app.domain.model.FollowEntityType.SERIES,
                    source,
                    seriesId,
                )
            } else {
                followRepository.follow(
                    org.readaloud.app.domain.model.FollowEntityType.SERIES,
                    source,
                    seriesId,
                    seriesName,
                )
            }
        }
    }

    /**
     * Work-level "read elsewhere" for one instalment. Keyed by the book's work
     * identity when known; otherwise by a per-recording fallback that stays
     * separate from playback positions and is fully reversible.
     */
    fun toggleReadElsewhere(book: Book) {
        val key = workKeyFor(book)
        val read = _uiState.value.rows.firstOrNull { it.book.id == book.id }?.readElsewhere == true
        viewModelScope.launch { seriesRepository.setWorkRead(key, !read) }
    }

    private fun workKeyFor(book: Book): String =
        book.workKey ?: "rec:${book.source.name}:${book.id}"

    private fun decode(value: String?): String =
        runCatching { URLDecoder.decode(value.orEmpty(), "UTF-8") }.getOrDefault(value.orEmpty())
}