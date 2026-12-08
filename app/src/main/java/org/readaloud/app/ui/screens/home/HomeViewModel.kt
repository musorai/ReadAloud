package org.readaloud.app.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CatalogGenres
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.ContinueSeriesPlanner
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.Recommendation
import org.readaloud.app.domain.model.RecommendationEngine
import org.readaloud.app.domain.model.RecommendationReason
import org.readaloud.app.domain.model.SavedSearch
import org.readaloud.app.domain.model.SeriesMerge
import org.readaloud.app.domain.model.Shelf
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SavedSearchRepository
import org.readaloud.app.domain.repository.SeriesRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.R
import org.readaloud.app.data.repository.SeriesCrossResolver
import org.readaloud.app.ui.screens.search.SavedSearchMapper
import org.readaloud.app.util.catching
import java.util.Locale
import javax.inject.Inject

/**
 * Home tab state: continue-listening list, and new releases for the preferred
 * source. The lanes are rebuilt by the pure [buildHomeShelves]; the
 * mini-player is the control surface for the current book. Context-free
 * (F7.10 review): reason labels arrive as string-resource ids resolved in
 * the UI, so the ViewModel is constructible on the JVM.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val playbackRepository: PlaybackRepository,
    private val settingsRepository: SettingsRepository,
    private val followRepository: FollowRepository,
    private val seriesRepository: SeriesRepository,
    private val entitySearchRepository: EntitySearchRepository,
    private val savedSearchRepository: SavedSearchRepository,
    private val discoveryRepository: DiscoveryRepository,
    private val seriesCrossResolver: SeriesCrossResolver,
) : ViewModel() {

    data class HomeUiState(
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
        val recommendations: List<Recommendation> = emptyList(),
    )

    /**
     * One pinned saved search and its rerun preview. The state lives next to
     * the pure shelf builder (F7.0 review) - [PinnedShelfState] in
     * HomeShelfBuilder.kt.
     */

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    // Recommendation signals (plan Task 15.2): all follow kinds, finished
    // recordings, the current book, and the listener's own preferences.
    private var lastFollows: List<Follow> = emptyList()
    private var finishedKeys: Set<String> = emptySet()
    private var lastCurrentKey: String? = null
    private var preferredLanguages: List<String> = emptyList()
    private var dismissedKeys: Set<String> = emptySet()
    private var hiddenShelves: List<String> = emptyList()
    private var shelfOrder: List<String> = emptyList()

    /**
     * One tracked rerun per pinned lane id, cancelled on rebuild (F7.10
     * review). Declared before `init`: the pinned-shelves collector fires
     * during construction and reads this map.
     */
    private val pinnedRetryJobs = mutableMapOf<String, Job>()

    // --- Session state the init-time collectors touch (F7 re-check) ---
    // Every field below is declared BEFORE `init`: with Dispatchers.Main.immediate
    // a collector launched during construction can run its first emission
    // synchronously, and an initializer that came later in the file would then
    // reset the field after the collector wrote it (a lost job reference, a
    // zeroed generation guard).

    /** The pinned lanes as last observed; Retry looks its lane up here. */
    private var lastPinned: List<SavedSearch> = emptyList()

    /** One rebuild job for the pinned lanes, cancelled by the next rebuild. */
    private var pinnedJob: Job? = null

    /** Follows of the SERIES kind on sources with entity listings. */
    private var lastSeriesFollows: List<Follow> = emptyList()

    /** Feed change markers: re-run only when the inputs really changed (H21). */
    private var lastFeedSources: List<BookSource>? = null
    private var lastFeedUrl: String? = null
    private var lastFeedLanguages: List<String>? = null
    private var lastExploreSources: List<BookSource>? = null
    private var feedJob: Job? = null
    private var exploreJob: Job? = null
    private var feedGeneration = 0L
    private var exploreGeneration = 0L

    init {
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
            settingsRepository.settings.collect { requestNewReleases() }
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
    }

    private fun rebuildPinnedShelves(pinned: List<SavedSearch>) {
        pinnedJob?.cancel()
        pinnedRetryJobs.values.forEach { it.cancel() }
        pinnedRetryJobs.clear()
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
            for (p in pinned) {
                runPinnedSearch(p)
            }
        }
    }

    /**
     * One pinned lane's rerun (M35): the saved query goes through the shared
     * mapper and only this lane's row is written - a Retry never flips the
     * other lanes back to loading.
     */
    private suspend fun runPinnedSearch(p: SavedSearch) {
        _uiState.update { s ->
            s.copy(pinnedShelves = s.pinnedShelves.map {
                if (it.search.id == p.id) it.copy(loading = true, error = false) else it
            })
        }
        recomputeShelves()
        val enabledSources = DiscoveryScope.enabledSources(settingsRepository.settings.first())
        val scope = listOfNotNull(p.query.source)
        if (scope.isEmpty() && enabledSources.isEmpty()) {
            // Zero enabled sources: the pinned row stays empty, not loading.
            _uiState.update { s ->
                s.copy(pinnedShelves = s.pinnedShelves.map {
                    if (it.search.id == p.id) it.copy(loading = false) else it
                })
            }
            return
        }
        val result = catching {
            // The saved search reruns through the federated discovery path
            // with its stored semantics (design 8): facets, language,
            // narration, focus, IA audio type and sort survive the rerun -
            // all through the one mapper (M34). The lane never shows entity
            // groups, so it skips the fan-out.
            discoveryRepository.search(
                SavedSearchMapper.toDiscoveryQuery(
                    p.query,
                    preferredLanguages = settingsRepository.settings.first().preferredLanguages,
                    pageSize = PINNED_PAGE_SIZE,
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

    /** Retry reloads its own lane only (M35); the other lanes keep their state. */
    fun retrySavedSearch(id: String) {
        val pinned = lastPinned.firstOrNull { it.id == id } ?: return
        // One tracked rerun per lane (F7.10 review): a second tap supersedes
        // the first instead of racing it.
        pinnedRetryJobs.remove(id)?.cancel()
        pinnedRetryJobs[id] = viewModelScope.launch { runPinnedSearch(pinned) }
    }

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
            catching {
                val ownPage = entitySearchRepository.booksFor(
                    EntityRefTarget(EntityPageKind.SERIES, follow.source, follow.externalId, follow.displayName),
                )
                // Review round 4, item 8: an INCOMPLETE page is unknown
                // ground truth - a next volume planned from it could name a
                // book the validation never verified. No suggestion from it.
                if (ownPage.incomplete) return@catching null
                val ownBooks = ownPage.books
                // K3 (provider design 4): the verified cross-provider partner
                // merges into the candidate listing; the planner then finds
                // the next eligible instalment across sources. Uncertain
                // matches never merge (SeriesMerge/Matcher rules).
                val partner = catching {
                    seriesCrossResolver.resolvePartner(follow)
                }.getOrNull()
                val partnerPage = partner?.let { p ->
                    catching {
                        entitySearchRepository.booksFor(
                            EntityRefTarget(
                                EntityPageKind.SERIES, p.source, p.externalId, p.name,
                            ),
                        )
                    }.getOrNull()
                }
                // Review round 5, minor 2: an incomplete page either side is
                // unknown ground truth - no next-volume suggestion from it.
                if (partnerPage?.incomplete == true) return@catching null
                val partnerBooks = partnerPage?.books.orEmpty()
                val books = SeriesMerge.merge(ownBooks, partnerBooks)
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

    /** Explicit, reversible skip: hides the series row until un-skipped (M29: one edit). */
    fun skipSeries(seriesId: String) {
        viewModelScope.launch {
            settingsRepository.addSkippedSeriesId(seriesId)
            rebuildSeriesLane()
        }
    }

    fun undoSkipSeries(seriesId: String) {
        viewModelScope.launch {
            settingsRepository.removeSkippedSeriesId(seriesId)
            rebuildSeriesLane()
        }
    }


    /**
     * (Re)loads the federated feed. A newer request supersedes an in-flight
     * one, and a stale result never overwrites fresher state: the generation
     * counter makes the last request win regardless of completion order.
     */
    private fun requestNewReleases() {
        feedJob?.cancel()
        val generation = ++feedGeneration
        feedJob = viewModelScope.launch {
            try {
                loadNewReleases(generation)
            } catch (e: CancellationException) {
                // H21: a cancelled job never leaves the lane's loading flag
                // stuck. Only the lane's own generation clears it - a
                // superseded job leaves the flag to the newest one, which
                // re-sets it before its own fetch.
                if (generation == feedGeneration) {
                    _uiState.update { it.copy(newReleasesLoading = false) }
                }
                throw e
            }
        }
    }

    /**
     * Federated Recently Available feed (unified catalogue design 4): one
     * browse query composes the enabled sources and merges their feeds.
     * Enablement, server URL or preferred-language changes re-run it through
     * the settings collector guard. The change markers land on SUCCESS only
     * (H21), so a failed feed is re-run by the next request.
     */
    private suspend fun loadNewReleases(generation: Long) {
        val settings = settingsRepository.settings.first()
        if (generation != feedGeneration) return
        val sources = DiscoveryScope.enabledSources(settings)
        if (sources == lastFeedSources && settings.absUrl == lastFeedUrl &&
            settings.preferredLanguages == lastFeedLanguages &&
            !_uiState.value.newReleasesError
        ) {
            // The guard passed while a superseded job's fetch may still have
            // set the flag (settings changed and reverted mid-fetch, F7.10
            // review): the settled lane is not loading.
            _uiState.update { it.copy(newReleasesLoading = false) }
            return
        }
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
        // The Explore Genres vocabulary loads in its own job (H21): a slow
        // genre-suggestion fetch never delays the feed.
        requestExploreGenres(sources)
        val result = catching {
            discoveryRepository.search(
                DiscoveryQuery(
                    // The feed honours the listening-language preference the
                    // same way search's PREFERRED mode does; the signature
                    // above re-runs it when the preference changes.
                    languages = settings.preferredLanguages,
                    page = 0,
                    pageSize = NEW_RELEASES_PAGE_SIZE,
                ),
            ).books
        }
        if (generation != feedGeneration) return
        result
            .onSuccess { books ->
                lastFeedSources = sources
                lastFeedUrl = settings.absUrl
                lastFeedLanguages = settings.preferredLanguages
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
     * runs the federated genre search. Runs as its own generation-guarded job,
     * separate from the feed (H21, F7.10 review).
     */
    private fun requestExploreGenres(sources: List<BookSource>) {
        exploreJob?.cancel()
        val generation = ++exploreGeneration
        exploreJob = viewModelScope.launch {
            try {
                loadExploreGenres(sources, generation)
            } catch (e: CancellationException) {
                if (generation == exploreGeneration) {
                    _uiState.update { it.copy(exploreLoading = false) }
                }
                throw e
            }
        }
    }

    private suspend fun loadExploreGenres(sources: List<BookSource>, generation: Long) {
        if (generation != exploreGeneration) return
        if (sources == lastExploreSources &&
            (_uiState.value.exploreGenres.isNotEmpty() || !_uiState.value.exploreLoading)
        ) {
            // Settled guard: never leave a superseded run's flag up (F7.10
            // review).
            _uiState.update { it.copy(exploreLoading = false) }
            return
        }
        _uiState.update { it.copy(exploreLoading = true) }
        val options = mutableListOf<Pair<String, String>>()
        if (BookSource.LIBRIVOX in sources) {
            options += CatalogGenres.LIBRIVOX_VERIFIED
                .map { it to it }
        }
        if (BookSource.AKNINGA in sources) {
            // Token = the section slug (the routing vocabulary); label = the
            // site's own name.
            options += CatalogGenres.AKNINGA_SECTIONS
        }
        if (BookSource.KNIGAVUHE in sources) {
            // Static vocabulary (finding 13): token = slug, label = site name.
            options += CatalogGenres.KNIGAVUHE_GENRES
        }
        if (BookSource.ABS_SERVER in sources) {
            options += catching { entitySearchRepository.genreSuggestions(BookSource.ABS_SERVER) }
                .getOrDefault(emptyList())
                .map { it to it }
        }
        // The marker lands with the state so a superseded run never clobbers
        // the newer vocabulary (H21).
        lastExploreSources = sources
        _uiState.update {
            it.copy(
                exploreGenres = options.distinctBy { (token, _) -> token.lowercase() },
                exploreLoading = false,
            )
        }
    }

    /**
     * Rebuild the Home lanes from the current continue list and new-releases
     * feed through the pure shelf builder; the state keeps the recommendation
     * list alongside the ordered shelves.
     */
    private fun recomputeShelves() {
        _uiState.update { s ->
            val (shelves, recommendations) = buildHomeShelves(
                inputs = HomeShelfInputs(
                    continueItems = s.continueItems,
                    newReleases = s.newReleases,
                    newReleasesLoading = s.newReleasesLoading,
                    newReleasesError = s.newReleasesError,
                    pinnedShelves = s.pinnedShelves,
                    continueSeries = s.continueSeries,
                    continueSeriesLoading = s.continueSeriesLoading,
                    continueSeriesError = s.continueSeriesError,
                    follows = lastFollows,
                    preferredLanguages = preferredLanguages,
                    finishedKeys = finishedKeys,
                    currentBookKey = lastCurrentKey,
                    dismissedKeys = dismissedKeys,
                    hiddenShelves = hiddenShelves,
                    shelfOrder = shelfOrder,
                ),
                reasonLabel = ::reasonLabelFor,
            )
            s.copy(shelves = shelves, recommendations = recommendations)
        }
    }

    /** Localized reason label for the recommendation card, as a res id. */
    private fun reasonLabelFor(reason: RecommendationReason): Int =
        when (reason) {
            is RecommendationReason.FollowedAuthor -> R.string.rec_reason_author
            is RecommendationReason.FollowedNarrator -> R.string.rec_reason_narrator
            is RecommendationReason.FollowedGenre -> R.string.rec_reason_genre
            is RecommendationReason.FollowedSeries -> R.string.rec_reason_series
            is RecommendationReason.PreferredLanguage -> R.string.rec_reason_language
        }

    /** Explicit "Not interested": suppresses and persists, undoable at once. */
    fun dismissRecommendation(key: String) {
        viewModelScope.launch {
            dismissedKeys = dismissedKeys + key
            // One single-edit repository write (re-check MINOR-6): the old
            // read-then-write could drop a concurrent dismissal.
            settingsRepository.addDismissedRecommendation(key)
            recomputeShelves()
        }
    }

    fun undoDismissRecommendation(key: String) {
        viewModelScope.launch {
            dismissedKeys = dismissedKeys - key
            settingsRepository.removeDismissedRecommendation(key)
            recomputeShelves()
        }
    }

    fun onRetryNewReleases() {
        requestNewReleases()
    }

    fun onRetrySeriesLane() {
        viewModelScope.launch { rebuildSeriesLane() }
    }

    private companion object {
        /** Browse preview depth for the federated Recently Available lane. */
        const val NEW_RELEASES_PAGE_SIZE = 20

        /** Pinned saved-search lane preview depth. */
        const val PINNED_PAGE_SIZE = 10
    }
}
