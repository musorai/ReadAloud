// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
import org.readaloud.app.data.imports.LibraryAudioOption
import org.readaloud.app.data.imports.LibraryHolding
import org.readaloud.app.data.imports.LibraryImportRepository
import org.readaloud.app.data.imports.completedRecordingLinks
import org.readaloud.app.data.imports.confirmedWorkKeys
import org.readaloud.app.data.imports.relatedPersonalSeries
import org.readaloud.app.data.imports.seriesExtras
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.EntityBooksPage
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.SeriesGaps
import org.readaloud.app.domain.model.SeriesMerge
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
    val importedRows: List<LibraryHolding> = emptyList(),
    val separateProviderOrder: Boolean = false,
    val canCompareProvider: Boolean = false,
    val checkingProvider: Boolean = false,
    val partnerUnverified: Boolean = false,
    val personalSeries: List<LibraryAudioOption> = emptyList(),
    val personalComparisonFailed: Boolean = false,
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

internal fun seriesSourceFromStored(value: String?): BookSource? =
    value?.let { BookSource.fromStoredOrNull(it) }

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
    val source: BookSource = seriesSourceFromStored(savedStateHandle["source"])
        ?: error("Unknown series source")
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
    private val partnerListing = MutableStateFlow<EntityBooksPage?>(null)
    private val personalListing = MutableStateFlow<Pair<LibraryAudioOption, EntityBooksPage>?>(null)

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
                combine(listing, partnerListing, personalListing, ::Triple),
                // Design 4.2 (UNCHANGED by contract): per-volume progress/
                // finished state is recording state, not list membership -
                // removed books keep their series-page state.
                playbackRepository.observeContinueListening(includeFinished = true),
                seriesRepository.observeWorkStates(),
                followRepository.observeFollows(),
                combine(settingsRepository.settings, libraryImports?.holdings ?: flowOf(emptyList()), ::Pair),
            ) { (page, partnerPage, personalPage), continueItems, workStates, follows, (settings, holdings) ->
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
                val confirmed = holdings.confirmedWorkKeys(settings)
                val enabled = DiscoveryScope.enabledSources(settings)
                fun withWorkKey(book: Book) = book.copy(workKey = book.workKey ?: confirmed[book.source to book.id])
                val own = page.books.map(::withWorkKey)
                val partner = partnerPage?.takeIf { it.books.any { book -> book.source in enabled } }
                val personalChoices = if (source == BookSource.ABS_SERVER) emptyList() else
                    holdings.relatedPersonalSeries(seriesName, own, settings)
                val personal = personalPage?.takeIf { it.first in personalChoices }?.second
                val other = (partner?.books.orEmpty() + personal?.books.orEmpty()).map(::withWorkKey)
                val recordings = (own + other).associateBy { it.source to it.id }
                val completed = continueItems.filter { it.isFinished }.mapNotNull {
                    it.book.workKey ?: recordings[it.book.source to it.book.id]?.workKey
                }.toSet()
                val active = continueItems.asSequence()
                    .filter { !it.isFinished && it.progressFraction?.let { progress -> progress > 0f && progress < 1f } == true }
                    .mapNotNull { recordings[it.book.source to it.book.id] }
                    .firstOrNull { book ->
                        book.workKey !in completed && !(overrides[workKeyFor(book)] ?:
                            ((book.source to book.id) in importedRecordings || book.workKey in importedWorks))
                    }
                val sharedOrder = SeriesMerge.compatibleOrder(own, other)
                val incomplete = page.incomplete || listOfNotNull(partner, personal).any { it.incomplete || it.nextPage != null }
                val rows = SeriesMerge.merge(own, other).map { book ->
                    val item = byKey["${book.source.name}:${book.id}"]
                    val importedCompletion = (book.source to book.id) in importedRecordings ||
                        book.workKey in importedWorks
                    SeriesRow(
                        book = book, positionLabel = book.seriesPosition, progressFraction = item?.progressFraction,
                        isFinished = item?.isFinished == true || book.workKey?.let { it in completed } == true,
                        readElsewhere = overrides[workKeyFor(book)] ?: importedCompletion,
                    )
                }
                val ordered = if (sharedOrder) rows else rows.filter { it.book.source == source }
                val mainRows = ordered.filter { SeriesGaps.wholePosition(it.positionLabel) != null }
                val missing = SeriesGaps.missingVolumes(mainRows.map { it.positionLabel })
                val first = mainRows.firstOrNull { SeriesGaps.wholePosition(it.positionLabel) == 1 }
                val next = mainRows.firstOrNull { !it.isFinished && !it.readElsewhere }
                val progressed = ordered.any { it.isFinished || it.readElsewhere }
                val nextVolume = next?.let { SeriesGaps.wholePosition(it.positionLabel) }
                val lastFinished = mainRows.filter { it.isFinished || it.readElsewhere }
                    .mapNotNull { SeriesGaps.wholePosition(it.positionLabel) }.maxOrNull()
                val firstMissingBeforeNext = missing.firstOrNull { nextVolume == null || it < nextVolume }
                _uiState.update { state ->
                    state.copy(
                        loading = false,
                        rows = rows,
                        missingVolumes = missing,
                        incomplete = incomplete,
                        separateProviderOrder = rows.any { it.book.source != source } && !sharedOrder,
                        canCompareProvider = partnerSource in enabled && source in enabled && partner == null,
                        personalSeries = personalChoices.filterNot { it == personalPage?.first && personal != null },
                        importedRows = holdings.seriesExtras(source, seriesId, own + other, settings),
                        nextPage = page.nextPage,
                        hiddenOnHome = homeSeriesId in settings.skippedSeriesIds,
                        activeBook = active,
                        firstKnownMainBook = first?.book.takeUnless { progressed },
                        nextBook = next?.book.takeIf {
                            progressed && !incomplete && page.nextPage == null && firstMissingBeforeNext == null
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
        partnerListing.value = null
        personalListing.value = null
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
            it.type == FollowEntityType.SERIES && it.source == source && it.externalId == seriesId
        }
        if (follow != null) loadPartner(follow)
    }

    private val partnerSource get() = when (source) {
        BookSource.KNIGAVUHE -> BookSource.AKNINGA
        BookSource.AKNINGA -> BookSource.KNIGAVUHE
        else -> null
    }

    fun compareProvider() {
        if (!_uiState.value.canCompareProvider || loadJob?.isActive == true) return
        loadJob = viewModelScope.launch {
            loadPartner(Follow(homeSeriesId, FollowEntityType.SERIES, source, seriesId, seriesName, 0), remember = false)
        }
    }

    fun comparePersonalSeries(option: LibraryAudioOption) {
        val targetId = option.seriesId ?: return
        val targetName = option.seriesName ?: return
        if (option !in _uiState.value.personalSeries || loadJob?.isActive == true) return
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(checkingProvider = true, personalComparisonFailed = false) }
            try {
                val settings = settingsRepository.settings.first()
                if (!option.matchesAccount(settings) || !DiscoveryScope.isEnabled(BookSource.ABS_SERVER, settings)) return@launch
                val result = catching {
                    entitySearchRepository.booksFor(EntityRefTarget(EntityPageKind.SERIES, BookSource.ABS_SERVER, targetId, targetName))
                }.getOrNull()
                val current = settingsRepository.settings.first()
                if (option.matchesAccount(current) && DiscoveryScope.isEnabled(BookSource.ABS_SERVER, current)) {
                    if (result == null || result.books.isEmpty()) {
                        _uiState.update { it.copy(personalComparisonFailed = true) }
                    } else {
                        // The listener confirmed this exact personal recording
                        // against a work on the current public series page.
                        personalListing.value = option to result.copy(books = result.books.map { book ->
                            if (book.id == option.id) book.copy(workKey = option.workKey) else book
                        })
                    }
                }
            } finally {
                _uiState.update { it.copy(checkingProvider = false) }
            }
        }
    }

    private suspend fun loadPartner(follow: Follow, remember: Boolean = true) {
        val otherSource = partnerSource ?: return
        val settings = settingsRepository.settings.first()
        if (!DiscoveryScope.isEnabled(source, settings) || !DiscoveryScope.isEnabled(otherSource, settings)) return
        _uiState.update { it.copy(checkingProvider = true, partnerUnverified = false) }
        try {
            val partner = catching { seriesCrossResolver.resolvePartner(follow, persistMatch = remember) }.getOrNull()
            if (partner != null && DiscoveryScope.isEnabled(partner.source, settingsRepository.settings.first())) {
                partnerListing.value = catching {
                    entitySearchRepository.booksFor(
                        EntityRefTarget(EntityPageKind.SERIES, partner.source, partner.externalId, partner.name),
                    )
                }.getOrNull()?.takeIf { it.books.isNotEmpty() }
            }
            if (partnerListing.value == null && !remember) {
                _uiState.update { it.copy(partnerUnverified = true) }
            }
        } finally {
            _uiState.update { it.copy(checkingProvider = false) }
        }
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