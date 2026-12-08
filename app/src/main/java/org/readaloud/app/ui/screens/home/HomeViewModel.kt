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
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.ContinueSeriesPlanner
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.model.Shelf
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.domain.model.ShelfState
import org.readaloud.app.domain.model.ShelfType
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SavedSearchRepository
import org.readaloud.app.domain.repository.SeriesRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.R
import org.readaloud.app.service.PlaybackService
import org.readaloud.app.service.sendPlayBook
import org.readaloud.app.util.catching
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
    private val followRepository: FollowRepository,
    private val seriesRepository: SeriesRepository,
    private val entitySearchRepository: EntitySearchRepository,
    private val savedSearchRepository: SavedSearchRepository,
    private val discoveryRepository: org.readaloud.app.domain.repository.DiscoveryRepository,
    private val seriesCrossResolver: org.readaloud.app.data.repository.SeriesCrossResolver,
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
        /** Continue Your Series lane (Phase 13): planned next instalments. */
        val continueSeries: List<ContinueSeriesPlanner.Planned> = emptyList(),
        val continueSeriesLoading: Boolean = false,
        val continueSeriesError: Boolean = false,
        /**
         * Explore Genres lane (Phase 11): the federated genre vocabulary union
         * as (token, label) pairs. The TOKEN is the canonical routing value
         * (akniga/Knigavuhe slugs, LibriVox/ABS display names); the LABEL is
         * what the chip shows (review finding 13: one token form across lane,
         * chips, vocabulary and query - this also fixes the pre-existing
         * akniga mismatch where the lane sent labels against a slug
         * vocabulary).
         */
        val exploreGenres: List<Pair<String, String>> = emptyList(),
        val exploreLoading: Boolean = false,
        /** Pinned saved searches rendered as Home shelves (Phase 12 completion). */
        val pinnedShelves: List<PinnedShelfState> = emptyList(),
        /** Shelf types the listener hid (preferences); the explore lane checks it. */
        val hiddenShelves: List<String> = emptyList(),
        /** RecommendationEngine output for the Recommended lane (Phase 15). */
        val recommendations: List<org.readaloud.app.domain.model.Recommendation> = emptyList(),
    )

    /** One pinned saved search and its rerun preview (text + source scope). */
    data class PinnedShelfState(
        val search: org.readaloud.app.domain.model.SavedSearch,
        val books: List<Book> = emptyList(),
        val loading: Boolean = true,
        val error: Boolean = false,
    )

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    // Recommendation signals (plan Task 15.2): all follow kinds, finished
    // recordings, the current book, and the listener's own preferences.
    private var lastFollows: List<org.readaloud.app.domain.model.Follow> = emptyList()
    private var finishedKeys: Set<String> = emptySet()
    private var lastCurrentKey: String? = null
    private var preferredLanguages: List<String> = emptyList()
    private var dismissedKeys: Set<String> = emptySet()
    private var hiddenShelves: List<String> = emptyList()
    private var shelfOrder: List<String> = emptyList()

    private var controller: MediaController? = null

    /** Completes when the connection resolves (null on failure) - finding 13. */
    private val controllerDeferred = kotlinx.coroutines.CompletableDeferred<MediaController?>()
    private var pollJob: Job? = null

    init {
        viewModelScope.launch {
            playbackRepository.observeAllPositions().collect { positions ->
                val latest = positions.maxByOrNull { it.updatedAt }
                refreshHero(latest)
            }
        }
        viewModelScope.launch {
            // Continue-listing removal design 4.2: the observations stay
            // UNFILTERED (listening history is never erased); the list
            // surfaces filter. ONE collection backs BOTH the continue lane
            // and the finished-suppression set (F2.8, M18): the JOIN-backed
            // flow is collected once and fans into both states.
            playbackRepository.observeContinueListening(includeFinished = true).collect { items ->
                finishedKeys = items.filter { it.isFinished }
                    .map { org.readaloud.app.domain.model.RecommendationEngine.key(it.book) }
                    .toSet()
                _uiState.update {
                    it.copy(
                        continueItems = items.filter {
                            it.position.removedAt == null && !it.isFinished
                        },
                    )
                }
                recomputeShelves()
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(skipIntervalSeconds = settings.skipIntervalSeconds) }
                requestNewReleases()
            }
        }
        // Phase 13: the Continue Your Series lane follows the followed-series set;
        // each rebuild fetches the provider's own ordered instalments and plans
        // the next eligible one. The lane carries independent state so a failing
        // series fetch never hides the other lanes.
        viewModelScope.launch {
            followRepository.observeFollows().collect { follows ->
                lastFollows = follows
                lastSeriesFollows = follows.filter {
                    it.type == FollowEntityType.SERIES && (
                        entitySearchRepository.supports(it.source) ||
                            // K3: akniga series listings are gated separately
                            // (its entity search stays off - review finding 7).
                            it.source == BookSource.AKNINGA
                        )
                }
                rebuildSeriesLane()
                recomputeShelves()
            }
        }
        // Finished recordings suppress re-recommendation; the current book and
        // the language/dismiss preferences feed the engine's signals.
        // Design 4.2 (UNCHANGED by contract): a removed FINISHED book stays
        // finished - the suppression set keeps seeing removed books, else a
        // removed book would be re-recommended or re-planned. (Since F2.8 the
        // finished keys ride in the ONE continue collection above.)
        viewModelScope.launch {
            // Design 4.2 (UNCHANGED by contract): the current-book key sees
            // removed books - a removed book still playing must keep
            // suppressing its series lane.
            playbackRepository.observeAllPositions().collect { positions ->
                lastCurrentKey = positions.maxByOrNull { it.updatedAt }
                    ?.let { "${it.bookSource.name}:${it.bookId}" }
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                preferredLanguages = settings.preferredLanguages
                dismissedKeys = settings.dismissedRecommendations.toSet()
                hiddenShelves = settings.hiddenShelves
                shelfOrder = settings.shelfOrder
                _uiState.update { it.copy(hiddenShelves = settings.hiddenShelves) }
                recomputeShelves()
            }
        }
        // Pinned saved searches render as Home shelves; each reruns its saved
        // query (text + source scope) against the current catalogues. The lane
        // is a preview: the full saved-search flow (genres, sort) reruns through
        // the Saved searches screen.
        viewModelScope.launch {
            savedSearchRepository.observePinned().collect { pinned ->
                lastPinned = pinned
                rebuildPinnedShelves(pinned)
            }
        }
        connectController()
    }

    private var lastPinned: List<org.readaloud.app.domain.model.SavedSearch> = emptyList()
    private var pinnedJob: Job? = null


    private fun rebuildPinnedShelves(pinned: List<org.readaloud.app.domain.model.SavedSearch>) {
        pinnedJob?.cancel()
        if (pinned.isEmpty()) {
            _uiState.update { it.copy(pinnedShelves = emptyList()) }
            recomputeShelves()
            return
        }
        pinnedJob = viewModelScope.launch {
            _uiState.update { s ->
                val existing = s.pinnedShelves.associateBy { it.search.id }
                s.copy(
                    pinnedShelves = pinned.map { p ->
                        existing[p.id]?.copy(search = p, loading = true, error = false)
                            ?: PinnedShelfState(search = p)
                    },
                )
            }
            recomputeShelves()
            val enabledSources =
                DiscoveryScope.enabledSources(settingsRepository.settings.first())
            for (p in pinned) {
                val scope = listOfNotNull(p.query.source)
                if (scope.isEmpty() && enabledSources.isEmpty()) {
                    // Zero enabled sources: the pinned row stays empty, not loading.
                    _uiState.update { s ->
                        s.copy(pinnedShelves = s.pinnedShelves.map {
                            if (it.search.id == p.id) it.copy(loading = false) else it
                        })
                    }
                    continue
                }
                val result = runCatching {
                    // The saved search reruns through the federated discovery
                    // path with its stored semantics (design 8): facets,
                    // language and sort survive the rerun.
                    discoveryRepository.search(
                        org.readaloud.app.domain.model.DiscoveryQuery(
                            text = p.query.text,
                            sources = scope,
                            genres = p.query.genres,
                            languages = p.query.languages,
                            languagesAll = p.query.languagesAll,
                            narration = p.query.narrationType,
                            duration = p.query.durationFacet,
                            listening = p.query.listeningFacet,
                            sort = when (p.query.sort) {
                                org.readaloud.app.domain.model.BrowseSort.NEWEST ->
                                    org.readaloud.app.domain.model.DiscoverySort.RECENT
                                org.readaloud.app.domain.model.BrowseSort.TITLE ->
                                    org.readaloud.app.domain.model.DiscoverySort.TITLE
                                org.readaloud.app.domain.model.BrowseSort.AUTHOR ->
                                    org.readaloud.app.domain.model.DiscoverySort.AUTHOR
                                null -> org.readaloud.app.domain.model.DiscoverySort.RELEVANCE
                            },
                            page = 0,
                            pageSize = 10,
                        ),
                    ).books
                }
                _uiState.update { s ->
                    s.copy(
                        pinnedShelves = s.pinnedShelves.map { row ->
                            if (row.search.id == p.id) {
                                row.copy(
                                    books = result.getOrDefault(emptyList()),
                                    loading = false,
                                    error = result.isFailure,
                                )
                            } else {
                                row
                            }
                        },
                    )
                }
                recomputeShelves()
            }
        }
    }

    fun retrySavedSearch(id: String) {
        rebuildPinnedShelves(lastPinned.filter { it.id == id }.ifEmpty { lastPinned })
    }

    private var lastSeriesFollows: List<org.readaloud.app.domain.model.Follow> = emptyList()

    /** Rebuilds the series lane from the current follows and local state. */
    private suspend fun rebuildSeriesLane() {
        val follows = lastSeriesFollows
        if (follows.isEmpty()) {
            _uiState.update {
                it.copy(continueSeries = emptyList(), continueSeriesLoading = false, continueSeriesError = false)
            }
            recomputeShelves()
            return
        }
        _uiState.update { it.copy(continueSeriesLoading = true) }
        recomputeShelves()
        val candidates = follows.mapNotNull { follow ->
            runCatching {
                val ownBooks = entitySearchRepository.booksFor(
                    EntityRefTarget(EntityPageKind.SERIES, follow.source, follow.externalId, follow.displayName),
                )
                // K3 (provider design 4): the verified cross-provider partner
                // merges into the candidate listing; the planner then finds
                // the next eligible instalment across sources. Uncertain
                // matches never merge (SeriesMerge/Matcher rules).
                val partner = runCatching {
                    seriesCrossResolver.resolvePartner(follow)
                }.getOrNull()
                val partnerBooks = partner?.let { p ->
                    runCatching {
                        entitySearchRepository.booksFor(
                            EntityRefTarget(
                                EntityPageKind.SERIES, p.source, p.externalId, p.name,
                            ),
                        )
                    }.getOrNull().orEmpty()
                }.orEmpty()
                val books = org.readaloud.app.domain.model.SeriesMerge.merge(ownBooks, partnerBooks)
                if (books.isEmpty()) null
                else ContinueSeriesPlanner.Candidate(follow.id, follow.displayName, follow.source, books)
            }.getOrNull()
        }
        // Design 4.2 (UNCHANGED by contract): the planner's finished set and
        // current book key see removed books - a removed finished instalment
        // IS finished (excluding it would re-plan it as "the next instalment").
        val finished = playbackRepository.observeContinueListening(includeFinished = true).first()
            .filter { it.isFinished }
            .map { ContinueSeriesPlanner.bookKey(it.book) }
            .toSet()
        // Work-level marks keyed per recording map back to book identity; work-key
        // based marks stay on the series page (no book identity to map here).
        val readElsewhere = seriesRepository.observeWorkStates().first()
            .mapNotNull { state ->
                state.workKey
                    .takeIf { it.startsWith("rec:") }
                    ?.removePrefix("rec:")
            }
            .toSet()
        val currentKey = playbackRepository.getMostRecentPosition()
            ?.let { "${it.bookSource.name}:${it.bookId}" }
        val skipped = settingsRepository.settings.first().skippedSeriesIds.toSet()
        val planned = ContinueSeriesPlanner.plan(
            candidates = candidates,
            finishedKeys = finished,
            readElsewhereKeys = readElsewhere,
            currentBookKey = currentKey,
            skippedSeriesIds = skipped,
        )
        _uiState.update {
            it.copy(
                continueSeries = planned,
                continueSeriesLoading = false,
                continueSeriesError = candidates.isEmpty(),
            )
        }
        recomputeShelves()
    }

    /**
     * Continue-listing removal (design 2.1): the book leaves the continue
     * list with its saved position intact (the row is parked in the trash).
     * The caller shows the undo snackbar; undo restores via
     * [undoRemoveFromContinue] - only the most recent removal is
     * snackbar-undoable, the trash covers the rest.
     */
    fun removeFromContinue(book: Book) {
        viewModelScope.launch { playbackRepository.removeFromContinue(book.id, book.source) }
    }

    /** Snackbar undo of [removeFromContinue]: clears the removal mark. */
    fun undoRemoveFromContinue(book: Book) {
        viewModelScope.launch { playbackRepository.restoreFromContinue(book.id, book.source) }
    }

    /** Explicit, reversible skip: hides the series row until un-skipped. */
    fun skipSeries(seriesId: String) {
        viewModelScope.launch {
            val current = settingsRepository.settings.first().skippedSeriesIds
            if (seriesId !in current) {
                settingsRepository.setSkippedSeriesIds(current + seriesId)
            }
            rebuildSeriesLane()
        }
    }

    fun undoSkipSeries(seriesId: String) {
        viewModelScope.launch {
            val current = settingsRepository.settings.first().skippedSeriesIds
            settingsRepository.setSkippedSeriesIds(current - seriesId)
            rebuildSeriesLane()
        }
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
            val c = org.readaloud.app.util.catching {
                val token = SessionToken(context, android.content.ComponentName(context, PlaybackService::class.java))
                MediaController.Builder(context, token).buildAsync().await()
            }.getOrNull()
            controller = c
            // Completes with null on failure so awaiters never hang (finding 13).
            controllerDeferred.complete(c)
            if (c != null) {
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

    private var lastFeedSources: List<BookSource>? = null
    private var lastFeedUrl: String? = null
    private var lastExploreSources: List<BookSource>? = null
    private var feedJob: Job? = null
    private var feedGeneration = 0L

    /**
     * (Re)loads the federated feed. A newer request supersedes an in-flight
     * one, and a stale result never overwrites fresher state: the generation
     * counter makes the last request win regardless of completion order.
     */
    private fun requestNewReleases() {
        feedJob?.cancel()
        val generation = ++feedGeneration
        feedJob = viewModelScope.launch { loadNewReleases(generation) }
    }

    /**
     * Federated Recently Available feed (unified catalogue design 4): one
     * browse query composes the enabled sources and merges their feeds.
     * Enablement changes re-run it through the settings collector guard.
     */
    private suspend fun loadNewReleases(generation: Long) {
        val settings = settingsRepository.settings.first()
        if (generation != feedGeneration) return
        val sources = DiscoveryScope.enabledSources(settings)
        if (sources == lastFeedSources && settings.absUrl == lastFeedUrl &&
            !_uiState.value.newReleasesError
        ) {
            return
        }
        lastFeedSources = sources
        lastFeedUrl = settings.absUrl
        _uiState.update { it.copy(newReleasesLoading = true) }
        recomputeShelves()
        if (sources.isEmpty()) {
            // Zero enabled sources: the discovery lane hides (the Discover tab
            // carries the manage-sources call to action); nothing is queried.
            _uiState.update {
                it.copy(newReleases = emptyList(), newReleasesLoading = false, newReleasesError = false)
            }
            return
        }
        loadExploreGenres(sources)
        val result = runCatching {
            discoveryRepository.search(
                org.readaloud.app.domain.model.DiscoveryQuery(
                    page = 0,
                    pageSize = NEW_RELEASES_PAGE_SIZE,
                ),
            ).books
        }
        if (generation != feedGeneration) return
        result
            .onSuccess { books ->
                _uiState.update { it.copy(newReleases = books, newReleasesLoading = false, newReleasesError = false) }
            }
            .onFailure {
                _uiState.update { it.copy(newReleasesLoading = false, newReleasesError = true) }
            }
        recomputeShelves()
    }

    /**
     * Explore Genres lane: the federated vocabulary union (design 5.1) - every
     * chip is a real filter for at least one enabled source, and a chip click
     * runs the federated genre search. A source without a vocabulary
     * contributes nothing rather than inventing genres.
     */
    private suspend fun loadExploreGenres(sources: List<BookSource>) {
        if (sources == lastExploreSources &&
            (_uiState.value.exploreGenres.isNotEmpty() || !_uiState.value.exploreLoading)
        ) {
            return
        }
        lastExploreSources = sources
        _uiState.update { it.copy(exploreLoading = true) }
        val options = mutableListOf<Pair<String, String>>()
        if (BookSource.LIBRIVOX in sources) {
            options += org.readaloud.app.domain.model.CatalogGenres.LIBRIVOX_VERIFIED
                .map { it to it }
        }
        if (BookSource.AKNINGA in sources) {
            // Token = the section slug (the routing vocabulary); label = the
            // site's own name.
            options += org.readaloud.app.domain.model.CatalogGenres.AKNINGA_SECTIONS
        }
        if (BookSource.KNIGAVUHE in sources) {
            // Static vocabulary (finding 13): token = slug, label = site name.
            options += org.readaloud.app.domain.model.CatalogGenres.KNIGAVUHE_GENRES
        }
        if (BookSource.ABS_SERVER in sources) {
            options += runCatching { entitySearchRepository.genreSuggestions(BookSource.ABS_SERVER) }
                .getOrDefault(emptyList())
                .map { it to it }
        }
        _uiState.update {
            it.copy(
                exploreGenres = options.distinctBy { (token, _) -> token.lowercase() },
                exploreLoading = false,
            )
        }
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
            // Recommendation candidates: the accessible catalogue already in
            // state (new releases feed + personal history). The engine is pure;
            // no fetch happens per render.
            // Design 4.2 classification (ACCEPTED, plan review finding 12):
            // candidates ride the lane collector's removal filter, so a removed
            // book is not re-recommended; the completedKeys/lastCurrentKey
            // suppression is unchanged (a removed FINISHED book stays
            // suppressed through it).
            val recCandidates = (s.newReleases + s.continueItems.map { it.book })
                .distinctBy { org.readaloud.app.domain.model.RecommendationEngine.key(it) }
            val recommendations = if (recCandidates.isEmpty()) {
                emptyList()
            } else {
                org.readaloud.app.domain.model.RecommendationEngine.plan(
                    recCandidates,
                    org.readaloud.app.domain.model.RecommendationSignals(
                        follows = lastFollows,
                        preferredLanguages = preferredLanguages,
                        completedKeys = finishedKeys,
                        currentBookKey = lastCurrentKey,
                        dismissedKeys = dismissedKeys,
                    ),
                )
            }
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
                            // The feed is paginated; the lane shows a bounded
                            // page, so it is the one lane with a See all target.
                            seeAll = true,
                        ),
                    )
                }
                if (recommendations.isNotEmpty()) {
                    add(
                        Shelf(
                            type = ShelfType.RECOMMENDED,
                            items = recommendations.map { rec ->
                                ShelfItem(
                                    book = rec.book,
                                    reasonLabel = reasonLabelFor(rec.reason),
                                )
                            },
                            state = ShelfState.SUCCESS,
                        ),
                    )
                }
                s.pinnedShelves.forEach { pinned ->
                    add(
                        Shelf(
                            type = ShelfType.SAVED_SEARCH,
                            items = pinned.books.map { ShelfItem(book = it) },
                            state = when {
                                pinned.books.isNotEmpty() -> ShelfState.SUCCESS
                                pinned.error -> ShelfState.ERROR
                                pinned.loading -> ShelfState.LOADING
                                else -> ShelfState.EMPTY
                            },
                            savedSearchId = pinned.search.id,
                            titleOverride = pinned.search.name,
                        ),
                    )
                }
                if (s.continueSeries.isNotEmpty() || s.continueSeriesLoading || s.continueSeriesError) {
                    add(
                        Shelf(
                            type = ShelfType.CONTINUE_SERIES,
                            items = s.continueSeries.map { planned ->
                                ShelfItem(
                                    book = planned.book,
                                    seriesLabel = planned.seriesName,
                                    seriesId = planned.seriesId,
                                )
                            },
                            state = when {
                                s.continueSeries.isNotEmpty() -> ShelfState.SUCCESS
                                s.continueSeriesError -> ShelfState.ERROR
                                else -> ShelfState.LOADING
                            },
                        ),
                    )
                }
            }
            // Shelf preferences (show/hide/reorder): hidden types drop out,
            // an explicit order re-sorts the lanes; both never touch data.
            var ordered = shelves
            if (shelfOrder.isNotEmpty()) {
                val rank: (ShelfType) -> Int = { type ->
                    val i = shelfOrder.indexOf(type.name)
                    if (i < 0) Int.MAX_VALUE else i
                }
                ordered = ordered.sortedBy { rank(it.type) }
            }
            if (hiddenShelves.isNotEmpty()) {
                ordered = ordered.filterNot { it.type.name in hiddenShelves }
            }
            s.copy(shelves = ordered, recommendations = recommendations)
        }
    }

    /** Localized reason label for the recommendation card. */
    private fun reasonLabelFor(reason: org.readaloud.app.domain.model.RecommendationReason): String =
        when (reason) {
            is org.readaloud.app.domain.model.RecommendationReason.FollowedAuthor ->
                context.getString(R.string.rec_reason_author)
            is org.readaloud.app.domain.model.RecommendationReason.FollowedNarrator ->
                context.getString(R.string.rec_reason_narrator)
            is org.readaloud.app.domain.model.RecommendationReason.FollowedGenre ->
                context.getString(R.string.rec_reason_genre)
            is org.readaloud.app.domain.model.RecommendationReason.FollowedSeries ->
                context.getString(R.string.rec_reason_series)
            is org.readaloud.app.domain.model.RecommendationReason.PreferredLanguage ->
                context.getString(R.string.rec_reason_language)
        }

    /** Explicit "Not interested": suppresses and persists, undoable at once. */
    fun dismissRecommendation(key: String) {
        viewModelScope.launch {
            dismissedKeys = dismissedKeys + key
            val current = settingsRepository.settings.first().dismissedRecommendations
            settingsRepository.setDismissedRecommendations((current + key).distinct())
            recomputeShelves()
        }
    }

    fun undoDismissRecommendation(key: String) {
        viewModelScope.launch {
            dismissedKeys = dismissedKeys - key
            val current = settingsRepository.settings.first().dismissedRecommendations
            settingsRepository.setDismissedRecommendations(current - key)
            recomputeShelves()
        }
    }

    fun onRetryNewReleases() {
        requestNewReleases()
    }

    fun onRetrySeriesLane() {
        viewModelScope.launch { rebuildSeriesLane() }
    }

    // --- Hero controls ---

    fun onPlayPause() {
        val state = _uiState.value
        val book = state.heroBook ?: return
        // The send awaits OUR connection (finding 13): no one-shot connection
        // whose release could kill the service mid-load.
        viewModelScope.launch {
            val c = controller ?: controllerDeferred.await()
            if (c == null || c.mediaItemCount == 0) {
                val pos = state.heroPosition
                if (c != null) {
                    catching {
                        c.sendPlayBook(
                            bookId = book.id,
                            source = book.source,
                            chapterId = pos?.chapterId,
                            positionMs = pos?.positionMs ?: -1L,
                        )
                    }
                }
                return@launch
            }
            if (c.isPlaying) c.pause() else c.play()
        }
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

        /** Browse preview depth for the federated Recently Available lane. */
        const val NEW_RELEASES_PAGE_SIZE = 20
    }
}