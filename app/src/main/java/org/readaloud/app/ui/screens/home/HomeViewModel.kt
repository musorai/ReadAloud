// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.readaloud.app.data.imports.LibraryHolding
import org.readaloud.app.data.imports.completedRecordingLinks
import org.readaloud.app.data.imports.confirmedWorkKeys
import org.readaloud.app.data.imports.libraryPersonalOrigin
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CatalogGenres
import org.readaloud.app.domain.model.DiscoveryGenres
import org.readaloud.app.domain.model.DiscoveryFavourite
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.FeedbackWeights
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.repository.FeedbackTargetKind
import org.readaloud.app.domain.model.ContinueSeriesPlanner
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.model.Recommendation
import org.readaloud.app.domain.model.RecommendationEngine
import org.readaloud.app.domain.model.RecommendationReason
import org.readaloud.app.domain.model.SavedSearch
import org.readaloud.app.domain.model.SeriesMerge
import org.readaloud.app.domain.model.Shelf
import org.readaloud.app.domain.model.WorkState
import org.readaloud.app.domain.repository.BookRepository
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
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.domain.model.DiscoveryAccess
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ProfileKind
import org.readaloud.app.domain.model.PopularRanking
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.domain.model.ShelfType
import javax.inject.Inject

internal fun isHomeFavouriteRating(rating: Number?): Boolean = (rating?.toDouble() ?: 0.0) >= 4.0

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
    private val feedbackRepository: org.readaloud.app.domain.repository.RecommendationFeedbackRepository,
    private val chartsLoader: org.readaloud.app.domain.repository.ExternalChartsLoader,
    private val profileStore: org.readaloud.app.data.local.prefs.DiscoveryProfileStore? = null,
    private val availability: org.readaloud.app.data.repository.HomeAvailability? = null,
    private val chapters: org.readaloud.app.data.local.db.dao.ChapterDao? = null,
    private val bookDao: org.readaloud.app.data.local.db.dao.BookDao? = null,
    private val libraryImports: org.readaloud.app.data.imports.LibraryImportRepository? = null,
    private val bookRepository: BookRepository,
) : ViewModel() {

    data class HomeUiState(
        val likes: Map<String, DiscoveryFavourite> = emptyMap(),
        val partialCatalogue: Boolean = false,
        val partialAvailability: Boolean = false,
        val hiddenFeedback: Set<String> = emptySet(),
        val markedRead: Set<String> = emptySet(),
        val continueItems: List<ContinueItem> = emptyList(),
        val newReleases: List<Book> = emptyList(),
        val newReleasesLoading: Boolean = true,
        val newReleasesError: Boolean = false,
        // --- Discovery personalization (discovery design section 1) ---
        /** Selected canonical interest genre IDs. */
        val interestGenres: List<String> = emptyList(),
        val favourites: List<DiscoveryFavourite> = emptyList(),
        val profiles: org.readaloud.app.domain.model.DiscoveryProfiles = org.readaloud.app.domain.model.DiscoveryProfiles(),
        val unavailableRatings: Set<ExternalProviderId> = emptySet(),
        val loadingRatings: Set<ExternalProviderId> = emptySet(),
        // A browsing filter shared by the Home preview and See all, separate from saved sources.
        val ratingFilters: Map<String, String> = emptyMap(),
        val profileItems: Map<String, List<org.readaloud.app.domain.model.ShelfItem>> = emptyMap(),
        /** The interests invitation was completed (Save or explicit Skip). */
        val interestSetupDone: Boolean = false,
        /** The first-setup invitation sheet is open (never auto-shown twice). */
        val showInterestSheet: Boolean = false,
        /** Mixed mode: external-only titles may appear in For you. */
        val includeExternalInRecommendations: Boolean = false,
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
        /** Explicit popularity-sorted free feeds (Litres), separate from releases. */
        val popularFreeFeeds: Map<BookSource, List<Book>> = emptyMap(),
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
    private var interestGenres: Set<String> = emptySet()
    private var personalRatings: Map<String, Int> = emptyMap()
    private var libraryFavourites: List<DiscoveryFavourite> = emptyList()
    private val importedHoldings = MutableStateFlow<List<LibraryHolding>>(emptyList())
    private var importedFinishedWorks: Set<String> = emptySet()
    private var importedFinishedRecordings: Set<String> = emptySet()
    private var completedBooks = emptyList<Book>()
    private var finishedWorks: Set<String> = emptySet()
    private var profileSources: Set<BookSource> = emptySet()
    private var ratingLists = emptyMap<ExternalProviderId, List<PopularRanking.Ranked.ChartRanked>>()
    private var nativeCharts: List<org.readaloud.app.domain.model.PopularRanking.Ranked.ChartRanked> = emptyList()
    private var feedbackWeights: Map<String, Double> = emptyMap()
    private var interestCandidates: List<Book> = emptyList()
    private var interestTopRatedRows: List<PopularRanking.Ranked.ChartRanked> = emptyList()
    private var interestCandidatesSignature: Pair<Set<String>, Set<BookSource>>? = null
    private var liveServerIds = emptySet<String>()
    private var includeExternalInRecommendations: Boolean = false
    private var linkedBooks = emptyList<Book>()
    private var chartMatches = emptyMap<ExternalListing, List<Book>>()
    private var localBooks = emptyList<Book>()
    private var olderFree = emptyList<Book>()
    private var chartScope: Pair<String?, Set<BookSource>>? = null
    private var browseJob: Job? = null

    /** The in-flight chart load (toggling off cancels it). */
    private var chartsJob: Job? = null

    /** The in-flight interest-genres fetch (a newer signature cancels it). */
    private var interestCandidatesJob: Job? = null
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
    private var explicitSeriesFollows: List<Follow> = emptyList()
    private var inferredSeries: List<Follow> = emptyList()
    private val lastSeriesFollows get() = (explicitSeriesFollows + inferredSeries).distinctBy(Follow::id)

    // --- Continue Your Series (F8.5/H25, B5): cached listings, no fetch per save ---

    /** Remote listing identity. Partner updates do not invalidate a fetch. */
    private data class SeriesLaneIdentity(val followIds: List<String>, val personalAccount: String?)
    private var seriesAccount: String? = null

    private data class CachedSeriesCandidates(
        val identity: SeriesLaneIdentity,
        val fetchedAt: Long,
        val candidates: List<ContinueSeriesPlanner.Candidate>,
    )

    /** The plan's inputs, re-derived without network on every change. */
    private data class SeriesPlanInputs(
        val finishedKeys: Set<String>,
        val finishedWorkKeys: Set<String>,
        val inferredSeries: List<Follow>,
        val currentUnfinishedKey: String?,
        val readElsewhereKeys: Set<String>,
        val skippedSeriesIds: Set<String>,
        val confirmedWorkKeys: Map<Pair<BookSource, String>, String>,
        val personalAccount: String?,
        /** Enabled source names (F8.5 review round, minor 4): a disabled
         *  partner's source loses its rows at plan time. */
        val enabledSourceNames: Set<String> = emptySet(),
    )

    private var seriesCandidates: CachedSeriesCandidates? = null
    private var seriesLaneJob: Job? = null

    /**
     * The identity the running lane job was started for (F8.5 review round,
     * major 2): the same-identity refresh must never cancel it.
     */
    private var seriesLaneRunningIdentity: SeriesLaneIdentity? = null

    /**
     * The wall clock, injectable for tests (F8.5 review round nit: the TTL
     * is verified against this, not the system clock).
     */
    internal var nowMs: () -> Long = { System.currentTimeMillis() }

    /** Feed change markers: re-run only when the inputs really changed (H21). */
    private var lastFeedSources: List<BookSource>? = null
    private var lastServer: List<String>? = null
    private var lastFeedLanguages: List<String>? = null
    private var lastExploreSources: List<BookSource>? = null
    private var feedJob: Job? = null
    private var exploreJob: Job? = null
    private var feedGeneration = 0L
    private var exploreGeneration = 0L

    /** Popular free-feed job + signature/generation guards (declared pre-init). */
    private var popularFreeFeedJob: Job? = null
    private var popularFreeFeedEnabledSignature: Boolean? = null
    private var popularFreeFeedGeneration = 0L

    init {
        chapters?.let { dao ->
            viewModelScope.launch {
                dao.observeBooksWithDownloads().collectLatest { rows ->
                    localBooks = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        rows.map { it.toDomain() }.filter { book ->
                            val parts = dao.getChapters(book.id, book.source.name)
                            parts.isNotEmpty() && parts.all { part ->
                                part.isDownloaded && part.localPath?.let { java.io.File(it).length() > 0 } == true
                            }
                        }
                    }
                    recomputeShelves()
                }
            }
        }
        viewModelScope.launch {
            seriesRepository.observeWorkStates().collect { states ->
                _uiState.update { it.copy(markedRead = states.filter(WorkState::readElsewhere).mapTo(hashSetOf(), WorkState::workKey)) }
                recomputeShelves()
            }
        }
        profileStore?.let { store ->
            viewModelScope.launch {
                combine(store.profiles, settingsRepository.settings) { profiles, settings ->
                    val sources = profiles.profiles.filter {
                        it.kind == ProfileKind.TOP_RATED &&
                            (it.id in profiles.pinnedIds || it.id == profiles.activeId) &&
                            it.allowsExternal(settings.includeExternalInRecommendations) && it.maxMinutes == null
                    }.flatMap { it.ratingProviders }.toSet() - ExternalProviderId.AUDIBLE
                    val market = org.readaloud.app.ui.screens.search.ExternalSearchController
                        .resolveStorefront(settings, java.util.Locale.getDefault().country)
                    (if (market == "US") "US" else "GB") to sources
                }.distinctUntilChanged().collectLatest { (market, sources) ->
                    ratingLists = emptyMap()
                    _uiState.update { it.copy(
                        loadingRatings = sources + it.loadingRatings.intersect(setOf(ExternalProviderId.AUDIBLE)),
                        unavailableRatings = it.unavailableRatings.intersect(setOf(ExternalProviderId.AUDIBLE)),
                    ) }
                    recomputeShelves()
                    coroutineScope {
                        for (provider in sources) launch {
                            val rows = catching { chartsLoader.loadRatings(provider, market) }.getOrDefault(emptyList())
                            ratingLists = ratingLists + (provider to rows.mapIndexed { index, listing ->
                                PopularRanking.Ranked.ChartRanked(listing, PopularRanking.Measure.RATING, index)
                            })
                            _uiState.update { it.copy(
                                loadingRatings = it.loadingRatings - provider,
                                unavailableRatings = if (rows.isEmpty()) it.unavailableRatings + provider else it.unavailableRatings,
                            ) }
                            recomputeShelves()
                        }
                    }
                }
            }
            viewModelScope.launch {
                store.likes.collect { likes ->
                    _uiState.update { it.copy(likes = likes) }
                    recomputeShelves()
                }
            }
            viewModelScope.launch {
                combine(store.profiles, store.ratings) { profiles, ratings -> profiles to ratings }.collect { (profiles, ratings) ->
                    personalRatings = ratings
                    _uiState.update { it.copy(profiles = profiles) }
                    recomputeShelves()
                }
            }
        }
        libraryImports?.let { imports ->
            // Confirmed import links can reuse cached public recordings locally.
            // Never submit the imported title or infer a link from a similar name.
            bookDao?.let { dao ->
                viewModelScope.launch {
                    imports.holdings.map { holdings ->
                        holdings.mapNotNull { it.linkedRecording }.filterNot { it.source == BookSource.ABS_SERVER }
                            .distinctBy { it.source to it.id }
                    }.distinctUntilChanged().collectLatest { links ->
                        linkedBooks = links.groupBy { it.source }.flatMap { (source, group) ->
                            group.chunked(500).flatMap { batch ->
                                dao.getByIds(batch.map { it.id }, source.name, includeUnkeyed = true).map { it.toDomain() }
                            }
                        }
                        recomputeShelves()
                    }
                }
            }
            viewModelScope.launch {
                imports.holdings.collect { holdings ->
                    importedHoldings.value = holdings
                    libraryFavourites = holdings.asSequence().filter { isHomeFavouriteRating(it.rating) }
                        .map { DiscoveryFavourite(it.book.title, it.book.author) }.distinct().take(100).toList()
                    recomputeShelves()
                }
            }
        }
        viewModelScope.launch {
            // Continue-listing removal design 4.2: the observations stay
            // UNFILTERED (listening history is never erased); the list
            // surfaces filter. ONE collection backs BOTH the continue lane
            // and the finished-suppression set (F2.8, M18): the JOIN-backed
            // flow is collected once and fans into both states.
            playbackRepository.observeContinueListening(includeFinished = true).collect { items ->
                completedBooks = items.filter { it.isFinished }.map { it.book }
                finishedWorks = completedBooks.mapNotNull { it.workKey }.toSet()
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
                explicitSeriesFollows = follows.filter {
                    it.type == FollowEntityType.SERIES && (
                        entitySearchRepository.supports(it.source) ||
                            // K3: akniga series listings are gated separately
                            // (its entity search stays off - review finding 7).
                            it.source == BookSource.AKNINGA
                        )
                }
                refreshSeriesLane(forceFetch = false)
                recomputeShelves()
            }
        }
        viewModelScope.launch {
            // F8.5 (B5): planning re-runs WITHOUT network whenever the plan's
            // inputs change distinctly - finished keys, the current unfinished
            // key, read-elsewhere marks, skipped series. A five-second
            // position save changes none of these distinctly; the candidates
            // always come from the cache and the inputs are re-read from
            // local state at plan time (never a network path).
            combine(
                playbackRepository.observeContinueListening(includeFinished = true),
                playbackRepository.observeAllPositions(),
                seriesRepository.observeWorkStates(),
                settingsRepository.settings,
                importedHoldings,
                ::deriveSeriesPlanInputs,
            )
                .distinctUntilChanged()
                .collect { inputs ->
                    importedFinishedWorks = inputs.finishedWorkKeys
                    importedFinishedRecordings = inputs.finishedKeys + inputs.readElsewhereKeys
                    recomputeShelves()
                    val previous = lastSeriesFollows.map(Follow::id)
                    inferredSeries = inputs.inferredSeries
                    val accountChanged = seriesAccount != inputs.personalAccount
                    seriesAccount = inputs.personalAccount
                    if (accountChanged) {
                        _uiState.update { it.copy(continueSeries = emptyList()) }
                        recomputeShelves()
                    }
                    if (accountChanged || previous != lastSeriesFollows.map(Follow::id)) {
                        refreshSeriesLane(forceFetch = false)
                        return@collect
                    }
                    seriesCandidates?.let { cached ->
                        // F8.5 review round (minor 5 + follow-up minor 2): the
                        // collector path honors the cache TTL too - a lapsed
                        // cache refetches instead of planning from stale
                        // listings, and the TTL path never cancels a running
                        // same-identity fetch.
                        if (nowMs() - cached.fetchedAt > SERIES_LANE_TTL_MS) {
                            refreshSeriesLane(forceFetch = true, respectRunning = true)
                        } else {
                            planSeriesLane(cached.candidates, SeriesLaneIdentity(lastSeriesFollows.map { it.id }, seriesAccount))
                        }
                    }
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
            combine(settingsRepository.settings, profileStore?.chartsEnabled ?: kotlinx.coroutines.flow.flowOf(true)) { settings, charts ->
                settings to charts
            }.collect { (settings, chartsEnabled) ->
                profileSources = DiscoveryScope.enabledSources(settings).toSet()
                val litresEnabled = BookSource.LITRES in profileSources
                if (litresEnabled != popularFreeFeedEnabledSignature) {
                    popularFreeFeedEnabledSignature = litresEnabled
                    requestPopularFreeFeed(litresEnabled)
                }
                preferredLanguages = settings.preferredLanguages
                dismissedKeys = settings.dismissedRecommendations.toSet()
                hiddenShelves = settings.hiddenShelves
                shelfOrder = settings.shelfOrder
                interestGenres = settings.discoveryInterestGenreIds.toSet()
                includeExternalInRecommendations = settings.includeExternalInRecommendations
                // Interest genres changed: fetch genre-browsed candidates from
                // the enabled sources (design section 2, bounded per genre).
                // The fetch runs OUTSIDE this collect iteration — its bounded
                // retry (up to 9s of backoff on an empty first pass) must
                // never blind the collector to later settings emissions
                // (v0.8.2 debug round: it delayed the mixed-mode toggle's
                // processing by exactly its backoff). A newer signature
                // cancels the older fetch.
                val interestScope = interestGenres to profileSources
                if (interestScope != interestCandidatesSignature) {
                    interestCandidatesSignature = interestScope
                    interestCandidates = emptyList()
                    val genres = interestGenres
                    val enabledSources = DiscoveryScope.enabledSources(settings)
                    interestCandidatesJob?.cancel()
                    interestCandidatesJob = viewModelScope.launch {
                        val candidates = loadInterestCandidates(genres, enabledSources)
                        interestCandidates = candidates
                        val genreRows = if (chartsEnabled && genres.isNotEmpty()) {
                            val gMarket = if (settings.discoveryStorefront.uppercase(java.util.Locale.ROOT) == "GB") "GB" else "US"
                            kotlinx.coroutines.coroutineScope {
                                genres.take(6).map { g ->
                                    async { catching { chartsLoader.loadGenreTopRated(g, gMarket) }.getOrDefault(emptyList()) }
                                }.toList().map { it.await() }.flatten()
                            }
                        } else emptyList()
                        interestTopRatedRows = genreRows.distinctBy { it.listing.listingId }
                        recomputeShelves()
                    }
                }
                includeExternalInRecommendations = settings.includeExternalInRecommendations
                // Legacy dismissal keys import idempotently as recording-level
                // suppression events (design section 2); the settings list
                // keeps being read alongside the store.
                feedbackRepository.importLegacy(settings.dismissedRecommendations)
                val storefront = org.readaloud.app.ui.screens.search.ExternalSearchController
                    .resolveStorefront(settings, java.util.Locale.getDefault().country)
                val chartMarket = storefront.takeIf { it == "GB" || it == "US" } ?: "GB"
                val nextScope = chartMarket.takeIf { chartsEnabled } to profileSources
                if (chartScope != nextScope) {
                    chartScope = nextScope
                    chartsJob?.cancel()
                    nativeCharts = emptyList()
                    chartMatches = emptyMap()
                    _uiState.update { state ->
                        state.copy(partialAvailability = false,
                            loadingRatings = if (chartsEnabled) state.loadingRatings + ExternalProviderId.AUDIBLE
                                else state.loadingRatings - ExternalProviderId.AUDIBLE,
                            unavailableRatings = state.unavailableRatings - ExternalProviderId.AUDIBLE)
                    }
                    if (chartsEnabled) chartsJob = viewModelScope.launch {
                        nativeCharts = catching { chartsLoader.loadNative(chartMarket) }.getOrDefault(emptyList())
                        _uiState.update { state ->
                            state.copy(loadingRatings = state.loadingRatings - ExternalProviderId.AUDIBLE,
                                unavailableRatings = if (nativeCharts.none { it.measure == PopularRanking.Measure.AUDIBLE_TOP_RATED })
                                    state.unavailableRatings + ExternalProviderId.AUDIBLE else state.unavailableRatings)
                        }
                        recomputeShelves()
                        availability?.check(
                            nativeCharts, nextScope.second, localBooks + _uiState.value.newReleases,
                            onChecked = { row, found, incomplete ->
                                if (incomplete) _uiState.update { it.copy(partialAvailability = true) }
                                if (found.isNotEmpty()) {
                                    chartMatches = chartMatches + (row to found)
                                    recomputeShelves()
                                }
                            },
                        )
                    }
                }
                _uiState.update {
                    it.copy(
                        hiddenFeedback = dismissedKeys,
                        hiddenShelves = settings.hiddenShelves,
                        interestGenres = settings.discoveryInterestGenreIds,
                        favourites = settings.discoveryFavourites,
                        interestSetupDone = settings.discoveryInterestSetupDone,
                        includeExternalInRecommendations = settings.includeExternalInRecommendations,
                    )
                }
                recomputeShelves()
            }
        }
        // Feedback events drive the group weights (design section 2): the
        // weights re-derive from the remaining events after every change.
        viewModelScope.launch {
            feedbackRepository.events.collect { events ->
                feedbackWeights = FeedbackWeights.compute(events) { it.reasonGroupId }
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

    fun filterRatings(profileId: String, source: String?) {
        _uiState.update { state ->
            state.copy(ratingFilters = if (source == null) state.ratingFilters - profileId
                else state.ratingFilters + (profileId to source))
        }
    }

    /** F8.5 (H25): Retry refetches the candidate listings, bypassing the cache. */
    fun onRetrySeriesLane() {
        refreshSeriesLane(forceFetch = true)
    }

    /**
     * One rebuild job for the series lane. Refresh rules (F8.5 review round,
     * major 2, and the follow-up lane-races round): a fetch already running
     * for THIS identity is never cancelled - a partner persisted mid-fetch
     * re-emits follows and must not restart the lane, and neither does the
     * collector's TTL path cancel it; a fresh cache for this identity only
     * re-plans (cancelling a fetch for a DIFFERENT identity the follow flow
     * moved away from - A -> B -> A must not stick on loading); only an
     * identity change, a lapsed cache or an explicit Retry refetches.
     */
    private fun refreshSeriesLane(forceFetch: Boolean, respectRunning: Boolean = false) {
        val identity = SeriesLaneIdentity(lastSeriesFollows.map { it.id }, seriesAccount)
        val runningForSameIdentity = seriesLaneJob?.isActive == true &&
            seriesLaneRunningIdentity == identity
        val cacheUsable = !forceFetch &&
            seriesCandidates?.identity == identity &&
            nowMs() - (seriesCandidates?.fetchedAt ?: 0L) <= SERIES_LANE_TTL_MS
        when {
            runningForSameIdentity && (!forceFetch || respectRunning) -> return
            cacheUsable -> {
                // A fresh cache plans from itself, superseding a fetch for a
                // DIFFERENT identity (the follow flow moved away from it).
                seriesLaneJob?.cancel()
                seriesLaneRunningIdentity = identity
                seriesLaneJob = viewModelScope.launch {
                    rebuildSeriesLane(forceFetch = false)
                }
            }
            else -> {
                seriesLaneJob?.cancel()
                seriesLaneRunningIdentity = identity
                seriesLaneJob = viewModelScope.launch { rebuildSeriesLane(forceFetch) }
            }
        }
    }

    /**
     * Rebuilds the series lane. The candidate listings are fetched only when
     * the SERIES follow identities change (partner fields never invalidate
     * the cache), when the cache's TTL has lapsed, or on an explicit Retry
     * (F8.5/H25); every other rebuild plans from the cache without network.
     */
    private suspend fun rebuildSeriesLane(forceFetch: Boolean) {
        val follows = lastSeriesFollows
        if (follows.isEmpty()) {
            seriesCandidates = null
            _uiState.update {
                it.copy(continueSeries = emptyList(), continueSeriesLoading = false, continueSeriesError = false)
            }
            recomputeShelves()
            return
        }
        val identity = SeriesLaneIdentity(follows.map { it.id }, seriesAccount)
        val cached = seriesCandidates
        val cacheUsable = !forceFetch && cached != null &&
            cached.identity == identity &&
            nowMs() - cached.fetchedAt <= SERIES_LANE_TTL_MS
        val candidates = if (cacheUsable) {
            cached.candidates
        } else {
            _uiState.update { it.copy(continueSeriesLoading = true, continueSeriesError = false) }
            recomputeShelves()
            val fetched = fetchCandidates(follows)
            // F8.5 review round (minor 8 + follow-up minor 1/2): a listing
            // set that contains failures is never cached - the failing
            // follow would stay missing until the TTL. The SUCCESSFUL
            // candidates still plan (one failing follow must not hide every
            // row), the failed lanes keep the error/Retry affordance, and
            // the STALE cache (a previous identity, possibly TTL-lapsed) is
            // dropped so the collector's TTL path neither replans from it
            // nor force-cancels a running same-identity fetch.
            seriesCandidates = null
            if (fetched.failedFollowIds.isEmpty()) {
                seriesCandidates = CachedSeriesCandidates(identity, nowMs(), fetched.candidates)
            } else {
                _uiState.update { it.copy(continueSeriesLoading = false, continueSeriesError = true) }
            }
            fetched.candidates
        }
        planSeriesLane(candidates, identity)
    }

    /**
     * Follows' listings fetch in parallel under a bounded concurrency limit
     * (F8.5); a failing lane is isolated (its follow contributes no
     * candidate; the others survive) and reported, so the caller can refuse
     * to cache a partially failed set (minor 8). A verified-empty listing is
     * not a failure - it just yields no candidate.
     */
    private data class SeriesLaneOutcome(
        val followId: String,
        val candidate: ContinueSeriesPlanner.Candidate?,
        val failed: Boolean,
    )

    private suspend fun fetchCandidates(
        follows: List<Follow>,
    ): SeriesLaneFetch = coroutineScope {
        val lanes = Semaphore(SERIES_LANE_CONCURRENCY)
        val outcomes = follows.map { follow ->
            async {
                lanes.withPermit {
                    val result = catching { buildCandidate(follow) }
                    SeriesLaneOutcome(
                        followId = follow.id,
                        candidate = result.getOrNull(),
                        failed = result.isFailure,
                    )
                }
            }
        }.awaitAll()
        SeriesLaneFetch(
            candidates = outcomes.mapNotNull { it.candidate },
            failedFollowIds = outcomes.filter { it.failed }.map { it.followId },
        )
    }
    private data class SeriesLaneFetch(
        val candidates: List<ContinueSeriesPlanner.Candidate>,
        val failedFollowIds: List<String>,
    )

    /**
     * One follow's merged candidate: the provider's own ordered listing plus
     * the verified partner's, when the partner's source is still enabled
     * (F8.5). The already-read partner-volume suppression and the
     * ambiguous-order rule live in [ContinueSeriesPlanner] (B6/K3.5).
     */
    private suspend fun buildCandidate(follow: Follow): ContinueSeriesPlanner.Candidate? {
        val ownPage = entitySearchRepository.booksFor(
            EntityRefTarget(EntityPageKind.SERIES, follow.source, follow.externalId, follow.displayName),
        )
        // Review round 4, item 8 (F6): an INCOMPLETE page is unknown ground
        // truth - a next volume planned from it could name a book the
        // validation never verified. No suggestion from it.
        if (ownPage.incomplete || ownPage.nextPage != null) return null
        val ownBooks = ownPage.books
        // Public history-derived candidates can use public series metadata
        // without creating a follow. Import-only candidates are personal.
        val partner = catching {
            seriesCrossResolver.resolvePartner(follow, persistMatch = explicitSeriesFollows.any { it.id == follow.id })
        }.getOrNull()
            ?.takeIf { partner ->
                org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                    partner.source,
                    settingsRepository.settings.first(),
                )
            }
        val partnerPage = partner
            ?.let { p ->
                catching {
                    entitySearchRepository.booksFor(
                        EntityRefTarget(EntityPageKind.SERIES, p.source, p.externalId, p.name),
                    )
                }.getOrNull()
            }
        // Review round 5, minor 2 (F6): an incomplete page either side is
        // unknown ground truth - no next-volume suggestion from it.
        if (partnerPage?.incomplete == true || partnerPage?.nextPage != null) return null
        val merged = org.readaloud.app.domain.model.SeriesMerge.merge(ownBooks, partnerPage?.books.orEmpty())
        if (merged.isEmpty()) return null
        return ContinueSeriesPlanner.Candidate(follow.id, follow.displayName, follow.source, merged, ownBooks + partnerPage?.books.orEmpty())
    }

    /** Plans the lane from the given candidates and the freshly read inputs. */
    private suspend fun planSeriesLane(
        candidates: List<ContinueSeriesPlanner.Candidate>,
        identity: SeriesLaneIdentity,
    ) {
        // F8.5 review round (minor 6): while a refetch for a NEW identity is
        // in flight, a cached set for the PREVIOUS one plans nothing - but a
        // freshly fetched (uncached) set always plans (minor 1: one failing
        // follow must not hide the successful rows).
        seriesCandidates?.let { cached ->
            if (cached.identity != identity) return
        }
        val inputs = computePlanInputs()
        if (identity.personalAccount != inputs.personalAccount) return
        // F8.5 review round (minor 4): a partner source disabled since the
        // fetch loses its rows at plan time - the enablement gate at fetch
        // time cannot retroactively cover a cached listing.
        val enabled = inputs.enabledSourceNames
        val plannable = candidates.map { candidate ->
            val raw = candidate.recordings.filter {
                it.source == candidate.source || it.source.name in enabled
            }.map { book ->
                book.copy(workKey = book.workKey ?: inputs.confirmedWorkKeys[book.source to book.id])
            }
            val (own, partner) = raw.partition { it.source == candidate.source }
            candidate.copy(books = SeriesMerge.merge(own, partner), recordings = raw)
        }
        val planned = ContinueSeriesPlanner.plan(
            candidates = plannable,
            finishedKeys = inputs.finishedKeys,
            readElsewhereKeys = inputs.readElsewhereKeys,
            finishedWorkKeys = inputs.finishedWorkKeys,
            currentBookKey = inputs.currentUnfinishedKey,
            skippedSeriesIds = inputs.skippedSeriesIds,
        )
        _uiState.update {
            it.copy(
                continueSeries = planned,
                continueSeriesLoading = false,
                continueSeriesError = lastSeriesFollows.isNotEmpty() && plannable.isEmpty(),
            )
        }
        recomputeShelves()
    }

    /** Reads the plan's inputs directly (before the combine collector spoke). */
    private suspend fun computePlanInputs(): SeriesPlanInputs {
        val items = playbackRepository.observeContinueListening(includeFinished = true).first()
        val positions = playbackRepository.observeAllPositions().first()
        val workStates = seriesRepository.observeWorkStates().first()
        val settings = settingsRepository.settings.first()
        return deriveSeriesPlanInputs(items, positions, workStates, settings, importedHoldings.value)
    }

    /** The plan inputs derived from local state (the B5 distinct key). */
    private fun deriveSeriesPlanInputs(
        items: List<ContinueItem>,
        positions: List<PlaybackPosition>,
        workStates: List<WorkState>,
        settings: AppSettings,
        holdings: List<LibraryHolding>,
    ): SeriesPlanInputs {
        val linked = holdings.completedRecordingLinks(settings, workStates)
        val finishedItems = items.filter { it.isFinished }
        val finished = finishedItems.map { "${it.book.source.name}:${it.book.id}" }.toSet() +
            linked.map { "${it.source.name}:${it.id}" }
        val markedRead = workStates.filter { it.readElsewhere }.map { it.workKey }
        val enabled = DiscoveryScope.enabledSources(settings)
        fun series(source: BookSource, stableId: String?, label: String?): Follow? {
            if (source !in enabled || (!entitySearchRepository.supports(source) && source != BookSource.AKNINGA) ||
                stableId.isNullOrBlank() || label.isNullOrBlank()
            ) return null
            return Follow("SERIES:${source.name}:$stableId", FollowEntityType.SERIES, source, stableId, label, 0L)
        }
        val fromPlayback = items.asSequence()
            .filter { it.isFinished || it.book.workKey?.let(markedRead::contains) == true ||
                "rec:${ContinueSeriesPlanner.bookKey(it.book)}" in markedRead }
            .sortedByDescending { it.position.updatedAt }
            .mapNotNull { item -> series(item.book.source, item.book.seriesId, item.book.seriesName) }
        // A private import can start a personal-server lane. Public series
        // routes come from playback or follows, never from import metadata.
        val fromPersonalLibrary = linked.asSequence().filter { it.source == BookSource.ABS_SERVER }
            .mapNotNull { series(it.source, it.seriesId, it.seriesName) }
        val inferred = (fromPlayback + fromPersonalLibrary)
            .distinctBy(Follow::id).take(12).toList()
        return SeriesPlanInputs(
            finishedKeys = finished,
            inferredSeries = inferred,
            finishedWorkKeys = finishedItems.mapNotNull { it.book.workKey?.takeIf(String::isNotBlank) }.toSet() +
                markedRead.filterNot { it.startsWith("rec:") } + linked.mapNotNull { it.workKey?.takeIf(String::isNotBlank) },
            currentUnfinishedKey = positions.maxByOrNull { it.updatedAt }
                ?.let { "${it.bookSource.name}:${it.bookId}" }
                ?.takeUnless { key -> key in finished },
            readElsewhereKeys = markedRead
                .mapNotNull { key ->
                    key
                        .takeIf { it.startsWith("rec:") }
                        ?.removePrefix("rec:")
                }
                .toSet(),
            skippedSeriesIds = settings.skippedSeriesIds.toSet(),
            confirmedWorkKeys = holdings.confirmedWorkKeys(settings),
            personalAccount = libraryPersonalOrigin(settings).takeIf { BookSource.ABS_SERVER in enabled },
            // F8.5 review round (minor 4): source enablement is a plan input -
            // disabling a partner's source replans without its rows.
            enabledSourceNames = DiscoveryScope.enabledSources(settings).map { it.name }.toSet(),
        )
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
            // F8.5: a skip re-plans from the cached candidates - no refetch.
            refreshSeriesLane(forceFetch = false)
        }
    }

    fun undoSkipSeries(seriesId: String) {
        viewModelScope.launch {
            settingsRepository.removeSkippedSeriesId(seriesId)
            refreshSeriesLane(forceFetch = false)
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
     * Litres' popularity-sorted free-audiobook feed (independent of New
     * releases). Fetched only while LITRES is enabled; enablement changes
     * cancel the previous job and bump the generation so a stale completion
     * never republishes. A source outage degrades to an empty feed without
     * touching the New releases state.
     */
    private fun requestPopularFreeFeed(enabled: Boolean) {
        popularFreeFeedJob?.cancel()
        val generation = ++popularFreeFeedGeneration
        if (!enabled) {
            _uiState.update { it.copy(popularFreeFeeds = emptyMap()) }
            recomputeShelves()
            return
        }
        popularFreeFeedJob = viewModelScope.launch {
            val page = catching { bookRepository.getPopularFreeFeed(BookSource.LITRES, page = 0) }.getOrNull()
            if (generation != popularFreeFeedGeneration) return@launch
            val books = page?.books.orEmpty()
            _uiState.update { state ->
                state.copy(popularFreeFeeds = if (books.isEmpty()) emptyMap() else mapOf(BookSource.LITRES to books))
            }
            recomputeShelves()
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
        val server = listOf(settings.absUrl, settings.absUsername, settings.absLibraryId, settings.absFolderId)
        if (sources == lastFeedSources && server == lastServer &&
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
        liveServerIds = emptySet()
        if (server != lastServer || sources.isEmpty()) {
            lastExploreSources = null
            exploreJob?.cancel()
            exploreGeneration++
            _uiState.update { it.copy(exploreGenres = emptyList(), exploreLoading = false) }
            _uiState.update { state -> state.copy(newReleases = state.newReleases.filterNot { it.source == BookSource.ABS_SERVER }) }
        }
        browseJob?.cancel()
        olderFree = emptyList()
        if (sources.isEmpty()) {
            lastFeedSources = emptyList()
            // Zero enabled sources: the discovery lane hides (the Discover tab
            // carries the manage-sources call to action); nothing is queried.
            _uiState.update {
                it.copy(newReleases = emptyList(), newReleasesLoading = false, newReleasesError = false, partialCatalogue = false)
            }
            recomputeShelves()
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
            )
        }
        if (generation != feedGeneration) return
        result
            .onSuccess { feed ->
                val books = feed.books
                if (!feed.cached && !feed.fromCache && feed.outcomes.any {
                        it.source == BookSource.ABS_SERVER && it.status == org.readaloud.app.domain.model.SourceStatus.OK
                    }) {
                    liveServerIds = books.filter { it.source == BookSource.ABS_SERVER && !it.offlineMetadata }
                        .mapTo(hashSetOf()) { it.id }
                }
                lastFeedSources = sources
                lastServer = server
                lastFeedLanguages = settings.preferredLanguages
                val free = sources.filter { it in DiscoveryAccess.STRUCTURAL_FULL }
                if (availability != null && free.isNotEmpty()) browseJob = viewModelScope.launch {
                    // A separate, bounded browse page brings older recordings into the pool.
                    val more = catching {
                        discoveryRepository.search(DiscoveryQuery(sources = free, page = 1,
                            languages = settings.preferredLanguages, pageSize = NEW_RELEASES_PAGE_SIZE,
                            includeEntities = false)).books
                    }.getOrDefault(emptyList())
                    if (sources != lastFeedSources || settings.preferredLanguages != lastFeedLanguages) return@launch
                    olderFree = more.filter { it.source in free }
                    recomputeShelves()
                }
                _uiState.update { it.copy(newReleases = books, newReleasesLoading = false, newReleasesError = false,
                    partialCatalogue = feed.partial || feed.partialPages || feed.cached) }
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
            val inputs = HomeShelfInputs(
                    continueItems = s.continueItems,
                    newReleases = s.newReleases.filter { it.source in profileSources || profileStore == null },
                    downloads = localBooks,
                    completedBooks = completedBooks,
                    liveServerIds = liveServerIds,
                    broaderCatalogue = olderFree + chartMatches.values.flatten() + linkedBooks.filter { it.source in profileSources },
                    newReleasesLoading = s.newReleasesLoading,
                    newReleasesError = s.newReleasesError,
                    pinnedShelves = s.pinnedShelves,
                    continueSeries = s.continueSeries,
                    continueSeriesLoading = s.continueSeriesLoading,
                    continueSeriesError = s.continueSeriesError,
                    follows = lastFollows,
                    preferredLanguages = preferredLanguages,
                    finishedKeys = finishedKeys + importedFinishedRecordings,
                    currentBookKey = lastCurrentKey,
                    dismissedKeys = dismissedKeys + s.markedRead,
                    hiddenShelves = hiddenShelves,
                    shelfOrder = shelfOrder,
                    interestGenres = interestGenres,
                    favourites = s.favourites + s.likes.values,
                    feedbackWeights = feedbackWeights,
                    interestCandidates = interestCandidates.filter { it.source in profileSources },
                    includeExternalInRecommendations = includeExternalInRecommendations,
                    popularFreeFeeds = s.popularFreeFeeds.filterKeys { it in profileSources },
            )
            val (shelves, recommendations) = buildHomeShelves(inputs)
            val profileItems = buildProfileItems(inputs, s.profiles, profileSources, personalRatings,
                libraryFavourites, finishedWorks + importedFinishedWorks, nativeCharts + interestTopRatedRows + ratingLists.values.flatten(), nowMs(), recommendations, ::reasonLabelFor, chartMatches.keys)
            val profilesById = s.profiles.profiles.associateBy { it.id }
            val pinned = s.profiles.pinnedIds.mapNotNull { id ->
                val profile = profilesById[id] ?: return@mapNotNull null
                val ranked = profileItems[id].orEmpty()
                val items = if (profile.sortByTitle && profile.kind !in setOf(ProfileKind.BESTSELLERS, ProfileKind.TOP_RATED)) {
                    ranked.sortedBy { it.book?.title?.lowercase(java.util.Locale.ROOT) }
                } else ranked
                org.readaloud.app.domain.model.Shelf(
                    type = org.readaloud.app.domain.model.ShelfType.DISCOVERY_PROFILE,
                    items = items.take(10),
                    state = when {
                        items.isNotEmpty() -> org.readaloud.app.domain.model.ShelfState.SUCCESS
                        profile.kind == ProfileKind.TOP_RATED && profile.allowsExternal(includeExternalInRecommendations) &&
                            profile.maxMinutes == null && profile.ratingProviders.any { it in s.loadingRatings } ->
                            org.readaloud.app.domain.model.ShelfState.LOADING
                        else -> org.readaloud.app.domain.model.ShelfState.EMPTY
                    },
                    profile = profile, seeAll = true,
                    chartMarket = items.firstOrNull()?.externalListing?.storefront
                        ?.takeIf { profile.kind == ProfileKind.BESTSELLERS },
                )
            }
            // Chart and release feeds supply candidates. Only pinned profiles add their rows.
            val visible = buildList {
                addAll(shelves)
                if (ShelfType.RECOMMENDED.name !in hiddenShelves) addAll(pinned)
            }.sortedBy { shelf ->
                val slot = if (shelf.profile != null) ShelfType.RECOMMENDED else shelf.type
                val index = if (shelfOrder.isEmpty()) {
                    org.readaloud.app.domain.model.DEFAULT_SHELF_ORDER.indexOf(slot)
                } else shelfOrder.indexOf(slot.name)
                if (index < 0) Int.MAX_VALUE else index
            }
            s.copy(shelves = visible, recommendations = recommendations, profileItems = profileItems)
        }
    }

    /**
     * Interest-genre candidates (discovery design section 2: "genre browse
     * where supported"): for each selected canonical genre, ONE bounded
     * source-scoped federation query per enabled source whose vocabulary
     * carries the genre ([DiscoveryGenres.action]) — akniga/Knigavuhe/LibriVox
     * sections, ABS facets. The results are REAL genre-matched books, not a
     * filter over whatever the news feed happens to carry. A cold-start
     * failure retries (bounded) so a flaky first fetch never leaves the
     * lane permanently empty.
     */
    private suspend fun loadInterestCandidates(
        genres: Set<String>,
        enabled: List<BookSource>,
    ): List<Book> {
        val collected = mutableListOf<Book>()
        val seen = mutableSetOf<String>()
        // Bounded retry: a cold-start network miss must not permanently
        // empty the interest candidates (discovery design section 2).
        repeat(2) { attempt ->
            collected.clear()
            seen.clear()
            for (genreId in genres) {
                for (source in enabled) {
                    val token = DiscoveryGenres.action(genreId, source) ?: continue
                    val outcome = catching {
                        discoveryRepository.search(
                            DiscoveryQuery(
                                text = "",
                                genres = listOf(token),
                                sources = listOf(source),
                                pageSize = 10,
                                includeEntities = false,
                            ),
                        )
                    }
                    outcome.getOrNull()?.books?.forEach { book ->
                        if (seen.add("${book.source.name}:${book.id}")) collected += book
                    }
                }
            }
            if (collected.isNotEmpty()) return collected
            kotlinx.coroutines.delay(3_000L * (attempt + 1))
        }
        return collected
    }

    /** Localized reason label for the recommendation card, as a res id. */
    private fun reasonLabelFor(reason: RecommendationReason): Int =
        when (reason) {
            is RecommendationReason.FavouriteAuthor -> R.string.rec_reason_favourite_author
            is RecommendationReason.FollowedAuthor -> R.string.rec_reason_author
            is RecommendationReason.FollowedNarrator -> R.string.rec_reason_narrator
            is RecommendationReason.FollowedGenre -> R.string.rec_reason_genre
            is RecommendationReason.FollowedSeries -> R.string.rec_reason_series
            is RecommendationReason.PreferredLanguage -> R.string.rec_reason_language
            is RecommendationReason.InterestGenre -> R.string.rec_reason_interest
        }

    suspend fun feedback(item: ShelfItem, action: CardAction): suspend () -> Unit {
        val key = item.feedbackKey()
        val book = item.book
        return when (action) {
            CardAction.MORE -> {
                val store = checkNotNull(profileStore)
                val previous = store.likes.first()[key]
                val favourite = DiscoveryFavourite(book?.title ?: item.externalListing!!.title,
                    book?.author ?: item.externalListing?.author.orEmpty())
                store.setLike(key, if (previous == null) favourite else null)
                suspend { store.setLike(key, previous) }
            }
            CardAction.LESS -> {
                val hidden = key in settingsRepository.settings.first().dismissedRecommendations
                val kind = when {
                    book == null -> FeedbackTargetKind.EXTERNAL_LISTING
                    book.workKey.isNullOrBlank() -> FeedbackTargetKind.CONNECTED_RECORDING
                    else -> FeedbackTargetKind.WORK
                }
                val author = (book?.author ?: item.externalListing?.author)?.takeIf { it.isNotBlank() }
                val previous = feedbackRepository.all().filter { it.targetKey == key && !it.legacyImport }
                if (hidden) {
                    settingsRepository.removeDismissedRecommendation(key)
                    previous.forEach { feedbackRepository.remove(it.id) }
                    suspend {
                        settingsRepository.addDismissedRecommendation(key)
                        previous.forEach { feedbackRepository.record(it.targetKind, key, it.reasonGroupId) }
                    }
                } else {
                    val event = feedbackRepository.record(kind, key, author?.let { "author:$it" })
                    try {
                        settingsRepository.addDismissedRecommendation(key)
                    } catch (error: Exception) {
                        feedbackRepository.remove(event.id)
                        throw error
                    }
                    suspend {
                        settingsRepository.removeDismissedRecommendation(key)
                        feedbackRepository.remove(event.id)
                    }
                }
            }
            CardAction.FINISHED -> {
                if (book != null) bookDao?.insertOrIgnore(book.toEntity())
                val previous = seriesRepository.getWorkState(key)
                seriesRepository.setWorkRead(key, previous?.readElsewhere != true)
                suspend {
                    if (previous == null) seriesRepository.clearWorkRead(key)
                    else seriesRepository.setWorkRead(key, previous.readElsewhere)
                }
            }
        }
    }

    /** Explicit "Not interested": suppresses and persists, undoable at once.
     *  The dismissal is ALSO a feedback event carrying the card's dominant
     *  reason group, so the group's weight weakens (design section 2). */
    fun dismissRecommendation(key: String) {
        viewModelScope.launch {
            dismissedKeys = dismissedKeys + key
            // One single-edit repository write (re-check MINOR-6): the old
            // read-then-write could drop a concurrent dismissal.
            settingsRepository.addDismissedRecommendation(key)
            val group = _uiState.value.recommendations
                .firstOrNull { RecommendationEngine.key(it.book) == key }
                ?.reason?.groupKey
            feedbackRepository.record(
                FeedbackTargetKind.CONNECTED_RECORDING,
                key,
                group,
            )
            recomputeShelves()
        }
    }

    fun undoDismissRecommendation(key: String) {
        viewModelScope.launch {
            dismissedKeys = dismissedKeys - key
            settingsRepository.removeDismissedRecommendation(key)
            // Undo removes EXACTLY its event: the weight re-derives from the
            // remaining events (design section 2).
            feedbackRepository.all()
                .filter { it.targetKey == key && !it.legacyImport }
                .forEach { feedbackRepository.remove(it.id) }
            recomputeShelves()
        }
    }

    fun onRetryNewReleases() {
        requestNewReleases()
    }

    // --- Interests sheet (discovery design section 1) ---

    /** The invitation was tapped: the sheet opens. Voluntary and repeatable. */
    fun openInterestSheet() {
        _uiState.update { it.copy(showInterestSheet = true) }
    }

    /** Back/outside dismissal: the DRAFT discards; NO onboarding decision records. */
    fun dismissInterestSheet() {
        _uiState.update { it.copy(showInterestSheet = false) }
    }

    /** Save interests: persists the canonical IDs and completes the invitation. */
    fun saveInterests(ids: List<String>, favourites: List<DiscoveryFavourite>) {
        viewModelScope.launch {
            settingsRepository.saveDiscoveryInterests(ids, favourites)
            _uiState.update { it.copy(showInterestSheet = false) }
        }
    }

    /** Explicit Skip: records that the prompt was seen; existing signals stay. */
    fun skipInterestSetup() {
        viewModelScope.launch {
            settingsRepository.setDiscoveryInterestSetupDone(true)
            _uiState.update { it.copy(showInterestSheet = false) }
        }
    }

    private companion object {
        /** Browse preview depth for the federated Recently Available lane. */
        const val NEW_RELEASES_PAGE_SIZE = 20

        /** Pinned saved-search lane preview depth. */
        const val PINNED_PAGE_SIZE = 10

        /** Series lane candidate listings refetch after this long (F8.5/H25). */
        const val SERIES_LANE_TTL_MS = 10L * 60 * 1000

        /** Bounded parallel listing fetches per lane rebuild (F8.5/H25). */
        const val SERIES_LANE_CONCURRENCY = 3
    }
}


enum class CardAction { MORE, LESS, FINISHED }

internal fun ShelfItem.feedbackKey(): String = book?.let {
    it.workKey?.takeIf(String::isNotBlank) ?: "rec:${it.source.name}:${it.id}"
} ?: checkNotNull(externalListing).let { "listing:${it.provider.name}:${it.storefront}:${it.listingId}" }
