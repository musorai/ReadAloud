package org.readaloud.app.ui.screens.series

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import org.readaloud.app.util.catching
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
    /** F5 review fix 4: the listing fetch failed - an error, never an empty series. */
    val loadFailed: Boolean = false,
    /** Review round 4, item 8: the listing omitted unvalidated candidates. */
    val incomplete: Boolean = false,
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
    private val seriesCrossResolver: org.readaloud.app.data.repository.SeriesCrossResolver,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // F7.10 (M38): Navigation decoded the route arguments once; no second
    // decode (it corrupted "+" to space and threw on a trailing "%").
    val source: BookSource = catching { BookSource.valueOf(savedStateHandle["source"] ?: "") }
        .getOrDefault(BookSource.ABS_SERVER)
    val seriesId: String = savedStateHandle.get<String>("seriesId").orEmpty()
    val seriesName: String = savedStateHandle.get<String>("seriesName").orEmpty()

    private val _uiState = MutableStateFlow(SeriesDetailUiState())
    val uiState: StateFlow<SeriesDetailUiState> = _uiState.asStateFlow()

    private val booksFlow = kotlinx.coroutines.flow.MutableStateFlow<List<Book>>(emptyList())

    init {
        // K3: akniga series pages are gated separately (this VM serves the
        // series route only; the listing is public and the source's entity
        // search stays off - review finding 7).
        val aknigaSeriesGate = source == BookSource.AKNINGA
        if (!entitySearchRepository.supports(source) && !aknigaSeriesGate) {
            _uiState.update { it.copy(loading = false, unsupported = true) }
        } else {
            viewModelScope.launch {
                val target = EntityRefTarget(EntityPageKind.SERIES, source, seriesId, seriesName)
                // F5 review fix 4: a failed listing is a NAMED error - the old
                // uncaught throw killed the loader coroutine, leaving the
                // screen spinning or reading as an empty series.
                val primary = org.readaloud.app.util.catching {
                    entitySearchRepository.booksFor(target)
                }
                if (primary.isFailure) {
                    _uiState.update { it.copy(loading = false, loadFailed = true) }
                    return@launch
                }
                val fetchedPage = primary.getOrDefault(
                    org.readaloud.app.domain.model.EntityBooksPage(),
                )
                // Review round 6, item 2: the listing is incomplete when the
                // OWN page OR the partner page says so (the last write used to
                // lose the partner's verdict).
                var incomplete = fetchedPage.incomplete
                var fetched = fetchedPage.books
                // K3 (provider design 4): a verified cross-provider partner
                // merges into the listing - provider-grouped or label-ordered
                // per SeriesMerge, with workKey-verified dedupe. Resolution
                // failures leave the followed source's listing intact.
                val follow = followRepository.observeFollows().first().firstOrNull {
                    it.type == org.readaloud.app.domain.model.FollowEntityType.SERIES &&
                        it.source == source && it.externalId == seriesId
                }
                if (follow != null) {
                    val partner = catching {
                        seriesCrossResolver.resolvePartner(follow)
                    }.getOrNull()
                    if (partner != null) {
                        val partnerPage = catching {
                            entitySearchRepository.booksFor(
                                EntityRefTarget(
                                    EntityPageKind.SERIES, partner.source, partner.externalId, partner.name,
                                ),
                            )
                        }.getOrNull()
                        // Review round 5, minor 2 + review round 6, item 2:
                        // the partner page's incompleteness is the merged
                        // listing's too.
                        if (partnerPage?.incomplete == true) {
                            incomplete = true
                        }
                        fetched = org.readaloud.app.domain.model.SeriesMerge.merge(
                            fetched,
                            partnerPage?.books.orEmpty(),
                        )
                    }
                }
                _uiState.update { it.copy(incomplete = incomplete) }
                booksFlow.value = fetched
            }
        }
        viewModelScope.launch {
            combine(
                booksFlow,
                // Design 4.2 (UNCHANGED by contract): per-volume progress/
                // finished state is recording state, not list membership -
                // removed books keep their series-page state.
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
}