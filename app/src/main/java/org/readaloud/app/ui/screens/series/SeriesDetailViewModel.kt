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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.data.imports.completedRecordingLinks
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityBooksPage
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
    val hiddenOnHome: Boolean = false,
    val activeBook: Book? = null,
    val firstKnownMainBook: Book? = null,
    val nextBook: Book? = null,
    val nextBookFillsGap: Boolean = false,
    val nextGap: Int? = null,
    val nextPage: Int? = null,
    val loadingMore: Boolean = false,
    val moreFailed: Boolean = false,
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
    private val settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
    private val seriesCrossResolver: org.readaloud.app.data.repository.SeriesCrossResolver,
    savedStateHandle: SavedStateHandle,
    private val libraryImports: LibraryImportRepository? = null,
) : ViewModel() {

    // F7.10 (M38): Navigation decoded the route arguments once; no second
    // decode (it corrupted "+" to space and threw on a trailing "%").
    val source: BookSource = catching { BookSource.valueOf(savedStateHandle["source"] ?: "") }
        .getOrDefault(BookSource.ABS_SERVER)
    val seriesId: String = savedStateHandle.get<String>("seriesId").orEmpty()
    val seriesName: String = savedStateHandle.get<String>("seriesName").orEmpty()

    private val _uiState = MutableStateFlow(SeriesDetailUiState())
    val uiState: StateFlow<SeriesDetailUiState> = _uiState.asStateFlow()

    /**
     * F8.8 (M48): the listing is NULL until the primary (own) fetch lands -
     * "not loaded yet" stays distinct from "an empty series". The own listing
     * shows as soon as it is there; the partner merges in when it resolves.
     */
    private val listing = MutableStateFlow<EntityBooksPage?>(null)

    /** One load job; Retry supersedes it (F8.8: the error state recovers). */
    private var loadJob: kotlinx.coroutines.Job? = null
    private var listingAccount: Triple<String, String, String>? = null
    private val target get() = EntityRefTarget(EntityPageKind.SERIES, source, seriesId, seriesName)

    private fun account(settings: AppSettings) =
        Triple(settings.absUrl, settings.absUsername, settings.absLibraryId).takeIf { source == BookSource.ABS_SERVER }

    private fun invalidateListing() {
        listing.value = null
        _uiState.update {
            it.copy(loading = false, loadFailed = true, rows = emptyList(), nextPage = null, loadingMore = false)
        }
    }

    init {
        // K3: akniga series pages are gated separately (this VM serves the
        // series route only; the listing is public and the source's entity
        // search stays off - review finding 7).
        val aknigaSeriesGate = source == BookSource.AKNINGA
        if (!entitySearchRepository.supports(source) && !aknigaSeriesGate) {
            _uiState.update { it.copy(loading = false, unsupported = true) }
        } else {
            loadJob = viewModelScope.launch { load() }
        }
        viewModelScope.launch {
            combine(
                listing,
                // Design 4.2 (UNCHANGED by contract): per-volume progress/
                // finished state is recording state, not list membership -
                // removed books keep their series-page state.
                playbackRepository.observeContinueListening(includeFinished = true),
                seriesRepository.observeWorkStates(),
                followRepository.observeFollows(),
                combine(settingsRepository.settings, libraryImports?.holdings ?: flowOf(emptyList()), ::Pair),
            ) { page, continueItems, workStates, follows, (settings, holdings) ->
                if (page == null) {
                    // F8.8 (M48): nothing fetched yet - keep the loading
                    // state, never read as an empty series.
                    return@combine
                }
                if (listingAccount != account(settings)) {
                    invalidateListing()
                    return@combine
                }
                val byKey = continueItems.associateBy { "${it.book.source.name}:${it.book.id}" }
                val overrides = workStates.associate { it.workKey to it.readElsewhere }
                val linked = holdings.completedRecordingLinks(settings, workStates)
                val importedRecordings = linked.map { it.source to it.id }.toSet()
                val importedWorks = linked.mapNotNull { it.workKey }.toSet()
                val completed = continueItems.filter { it.isFinished }.mapNotNull { it.book.workKey }.toSet()
                val rows = page.books.map { book ->
                    val item = byKey["${book.source.name}:${book.id}"]
                    val importedCompletion = (book.source to book.id) in importedRecordings ||
                        book.workKey in importedWorks
                    SeriesRow(
                        book = book, positionLabel = book.seriesPosition, progressFraction = item?.progressFraction,
                        isFinished = item?.isFinished == true || book.workKey?.let { it in completed } == true,
                        readElsewhere = overrides[workKeyFor(book)] ?: importedCompletion,
                    )
                }
                val primary = rows.filter { it.book.source == source }
                val mainRows = primary.filter { SeriesGaps.wholePosition(it.positionLabel) != null }
                val missing = SeriesGaps.missingVolumes(primary.map { it.positionLabel })
                val first = mainRows.firstOrNull { SeriesGaps.wholePosition(it.positionLabel) == 1 }
                val next = mainRows.firstOrNull { !it.isFinished && !it.readElsewhere }
                val progressed = primary.any { it.isFinished || it.readElsewhere }
                val nextVolume = next?.let { SeriesGaps.wholePosition(it.positionLabel) }
                val lastFinished = mainRows.filter { it.isFinished || it.readElsewhere }
                    .mapNotNull { SeriesGaps.wholePosition(it.positionLabel) }.maxOrNull()
                val firstMissingBeforeNext = missing.firstOrNull { nextVolume == null || it < nextVolume }
                _uiState.update { state ->
                    state.copy(
                        loading = false,
                        rows = rows,
                        missingVolumes = missing,
                        incomplete = page.incomplete,
                        nextPage = page.nextPage,
                        hiddenOnHome = homeSeriesId in settings.skippedSeriesIds,
                        activeBook = rows.firstOrNull { !it.isFinished && !it.readElsewhere &&
                            it.progressFraction?.let { progress -> progress > 0f && progress < 1f } == true }?.book,
                        firstKnownMainBook = first?.book.takeUnless { progressed },
                        nextBook = next?.book.takeIf {
                            progressed && !page.incomplete && page.nextPage == null && firstMissingBeforeNext == null
                        },
                        nextBookFillsGap = nextVolume != null && lastFinished != null && nextVolume < lastFinished,
                        nextGap = firstMissingBeforeNext.takeIf { progressed },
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

    /** F8.8 (M48): the error state recovers - Retry reruns the whole load. */
    fun retry() {
        _uiState.update { it.copy(loading = true, loadFailed = false, loadingMore = false, moreFailed = false) }
        loadJob?.cancel()
        loadJob = viewModelScope.launch { load() }
    }

    /**
     * One load pass: the OWN listing lands first (the page is usable before
     * any partner work - F8.8/M48), then a verified partner merges into it.
     * A failed own listing is a named error (F5 review fix 4); a failed
     * partner resolution leaves the own listing intact.
     */
    fun loadMore() {
        val page = _uiState.value.nextPage ?: return
        if (loadJob?.isActive == true) return
        _uiState.update { it.copy(loadingMore = true, moreFailed = false) }
        loadJob = viewModelScope.launch {
            val prior = listing.value
            if (prior == null || account(settingsRepository.settings.first()) != listingAccount) {
                invalidateListing()
                return@launch
            }
            val result = catching { entitySearchRepository.booksFor(target, page) }.getOrNull()
            if (listing.value == null || account(settingsRepository.settings.first()) != listingAccount) {
                invalidateListing()
                return@launch
            }
            if (result == null) {
                _uiState.update { it.copy(loadingMore = false, moreFailed = true) }
                return@launch
            }
            listing.value = prior.copy(
                nextPage = result.nextPage,
                incomplete = prior.incomplete || result.incomplete,
                books = (prior.books + result.books).distinctBy { it.source to it.id },
            )
            _uiState.update { it.copy(loadingMore = false) }
        }
    }

    private suspend fun load() {
        val openingAccount = account(settingsRepository.settings.first())
        val primary = catching { entitySearchRepository.booksFor(target) }
        val ownPage = primary.getOrNull() ?: run {
            _uiState.update { it.copy(loading = false, loadFailed = true) }
            return
        }
        // The followed source's listing shows NOW, before the partner resolves;
        // the OWN page's incompleteness is the listing's until the partner says
        // otherwise (F6 review round 6, item 2).
        val currentAccount = account(settingsRepository.settings.first())
        // The first connection refresh may choose a library when none was stored.
        val selectedInitialLibrary = openingAccount != null && openingAccount.third.isBlank() &&
            openingAccount.copy(third = currentAccount?.third.orEmpty()) == currentAccount
        val accountUnchanged = openingAccount == currentAccount || selectedInitialLibrary
        if (!accountUnchanged) {
            invalidateListing()
            return
        }
        listingAccount = currentAccount
        listing.value = ownPage
        _uiState.update { it.copy(loading = false, loadFailed = false) }

        val follow = followRepository.observeFollows().first().firstOrNull {
            it.type == org.readaloud.app.domain.model.FollowEntityType.SERIES &&
                it.source == source && it.externalId == seriesId
        } ?: return
        // K3 (provider design 4): a verified cross-provider partner merges
        // into the listing - provider-grouped or label-ordered per
        // SeriesMerge, with workKey-verified dedupe. F8.5: a persisted
        // partner is used only while its source is enabled.
        val partner = catching {
            seriesCrossResolver.resolvePartner(follow)
        }.getOrNull()
            ?.takeIf { partner ->
                // F8.5: a persisted partner is used only while its source is
                // enabled (design 3).
                org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                    partner.source,
                    settingsRepository.settings.first(),
                )
            }
        if (partner == null) return
        val partnerPage = catching {
            entitySearchRepository.booksFor(
                EntityRefTarget(
                    EntityPageKind.SERIES, partner.source, partner.externalId, partner.name,
                ),
            )
        }.getOrNull() ?: return
        // The partner page's incompleteness is the merged listing's too
        // (F6 review round 5, minor 2 + review round 6, item 2).
        listing.value = ownPage.copy(
            incomplete = ownPage.incomplete || partnerPage.incomplete,
            books = org.readaloud.app.domain.model.SeriesMerge.merge(ownPage.books, partnerPage.books),
        )
    }

    private val homeSeriesId get() = "SERIES:${source.name}:$seriesId"

    fun toggleHomeVisibility() {
        viewModelScope.launch {
            if (homeSeriesId in settingsRepository.settings.first().skippedSeriesIds) {
                settingsRepository.removeSkippedSeriesId(homeSeriesId)
            } else {
                settingsRepository.addSkippedSeriesId(homeSeriesId)
            }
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
        val read = _uiState.value.rows.firstOrNull { workKeyFor(it.book) == key }?.readElsewhere == true
        viewModelScope.launch { seriesRepository.setWorkRead(key, !read) }
    }

    private fun workKeyFor(book: Book): String =
        book.workKey ?: "rec:${book.source.name}:${book.id}"
}