// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.DiscoverPoolRepository
import org.readaloud.app.data.repository.IaNewReleaseAvailability
import org.readaloud.app.data.repository.RatingSnapshotStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryFavourite
import org.readaloud.app.domain.model.DiscoveryGenres
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RANK_SNAPSHOT_DEFAULT
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.model.Storefronts
import org.readaloud.app.domain.model.defaultProviderBrandLabel
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.FollowCoverSource
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.domain.repository.StoredUpdateCountSource
import org.readaloud.app.domain.repository.UpdateRepository
import org.readaloud.app.util.DiscoveryClock

sealed interface MosaicTarget {
    data class CanonicalGenre(
        val id: String,
        val scopedSources: List<BookSource>,
    ) : MosaicTarget

    data class SourceChart(
        val source: ShelfSource,
        val measure: ShelfMeasure,
    ) : MosaicTarget
}

data class MosaicSpec(
    val key: String,
    val kickerRes: Int,
    val titleRes: Int,
    val subRes: Int,
    val coverUrls: List<String>,
    val target: MosaicTarget,
)

data class DiscoverFeedUiState(
    val market: String = "US",
    val enabledSources: List<BookSource> = emptyList(),
    val zeroSourcesEnabled: Boolean = false,
    val chartsEnabled: Boolean = true,
    val litresEnabled: Boolean = false,
    val ratingIndex: RatingIndex = RatingIndex.empty(),
    val selectedGlanceTab: ShelfSource = ShelfSource.AUDIBLE,
    val effectiveGlanceTab: ShelfSource = ShelfSource.AUDIBLE,
    val audiblePool: List<PopularRanking.Ranked.ChartRanked> = emptyList(),
    val applePool: List<ExternalListing> = emptyList(),
    val litresPool: List<Book> = emptyList(),
    val classicsPool: List<Book> = emptyList(),
    val newReleasesItems: List<Book> = emptyList(),
    val newReleasesAvailableSources: List<BookSource> = emptyList(),
    val newReleasesSourceFilter: BookSource? = null,
    val newReleasesLoading: Boolean = false,
    val interestGenreIds: List<String> = emptyList(),
    val interestFavourites: List<DiscoveryFavourite> = emptyList(),
    val activeInterestGenreId: String = "fantasy_scifi",
    val activeGenreSources: List<BookSource> = emptyList(),
    val isColdStartInterest: Boolean = true,
    val followModule: FollowModuleState = FollowModuleState(FollowModuleMode.HIDDEN),
    val genreItems: List<Book> = emptyList(),
    val genreLoadedOnce: Boolean = false,
    val interestSheetOpen: Boolean = false,
)

internal fun genreModuleVisibleFor(state: DiscoverFeedUiState): Boolean {
    val mappedSources = state.enabledSources.filter {
        DiscoveryGenres.action(state.activeInterestGenreId, it) != null
    }
    return mappedSources.isNotEmpty() && (!state.genreLoadedOnce || state.genreItems.isNotEmpty())
}

internal fun chartGlanceTabs(
    chartsEnabled: Boolean,
    litresEnabled: Boolean,
): List<ShelfSource> = buildList {
    if (chartsEnabled) add(ShelfSource.AUDIBLE)
    add(ShelfSource.APPLE)
    if (litresEnabled) add(ShelfSource.LITRES)
}

internal fun effectiveGlanceTab(
    selected: ShelfSource,
    tabs: List<ShelfSource>,
): ShelfSource = selected.takeIf { it in tabs }
    ?: (if (ShelfSource.APPLE in tabs) ShelfSource.APPLE else tabs.first())

internal fun chartGlanceItems(
    state: DiscoverFeedUiState,
    limit: Int = 5,
): List<SourceShelfItem> {
    val pool: SourceChartsRawPool = when (state.effectiveGlanceTab) {
        ShelfSource.AUDIBLE -> SourceChartsRawPool.Audible(state.audiblePool)
        ShelfSource.APPLE -> SourceChartsRawPool.Apple(state.applePool)
        ShelfSource.LITRES -> SourceChartsRawPool.Litres(state.litresPool)
    }
    return projectSourceShelf(state.effectiveGlanceTab, ShelfMeasure.POPULAR, pool).take(limit)
}

internal fun mosaicSpecsForPools(
    classicsPool: List<Book>,
    applePool: List<ExternalListing>,
    audiblePool: List<PopularRanking.Ranked.ChartRanked>,
    chartsEnabled: Boolean,
    openClassicsSources: List<BookSource>,
): List<MosaicSpec> = buildList {
    val classicsCovers = classicsPool
        .mapNotNull { it.coverUrl?.takeIf(String::isNotBlank) }
        .distinct()
        .take(4)
    if (openClassicsSources.isNotEmpty() && classicsCovers.size >= 2) {
        add(
            MosaicSpec(
                key = "classics",
                kickerRes = R.string.discover_v2_kicker_open,
                titleRes = R.string.genre_classics,
                subRes = R.string.discover_v2_open_catalogues,
                coverUrls = classicsCovers,
                target = MosaicTarget.CanonicalGenre("classics", openClassicsSources),
            ),
        )
    }

    val appleCovers = applePool
        .mapNotNull { it.coverUrl?.takeIf(String::isNotBlank) }
        .distinct()
        .take(4)
    if (appleCovers.size >= 2) {
        add(
            MosaicSpec(
                key = "apple",
                kickerRes = R.string.discover_v2_kicker_apple,
                titleRes = R.string.discover_v2_apple_mosaic_title,
                subRes = R.string.discover_v2_native_order_sub,
                coverUrls = appleCovers,
                target = MosaicTarget.SourceChart(ShelfSource.APPLE, ShelfMeasure.POPULAR),
            ),
        )
    }

    if (chartsEnabled) {
        val bestSellersCovers = audiblePool
            .filter { it.measure == PopularRanking.Measure.AUDIBLE_BESTSELLERS }
            .mapNotNull { it.listing.coverUrl?.takeIf(String::isNotBlank) }
            .distinct()
            .take(4)
        val audibleCovers = if (bestSellersCovers.size >= 2) {
            bestSellersCovers
        } else {
            audiblePool
                .mapNotNull { it.listing.coverUrl?.takeIf(String::isNotBlank) }
                .distinct()
                .take(4)
        }
        if (audibleCovers.size >= 2) {
            add(
                MosaicSpec(
                    key = "audible",
                    kickerRes = R.string.discover_v2_kicker_audible,
                    titleRes = R.string.discover_v2_audible_mosaic_title,
                    subRes = R.string.discover_v2_native_order_sub,
                    coverUrls = audibleCovers,
                    target = MosaicTarget.SourceChart(ShelfSource.AUDIBLE, ShelfMeasure.POPULAR),
                ),
            )
        }
    }
}

internal fun newReleaseDateMs(book: Book): Long? = book.addedAt?.takeIf {
    book.source in setOf(
        BookSource.ABS_SERVER,
        BookSource.INTERNET_ARCHIVE,
        BookSource.KNIGAVUHE,
    ) && it > 0L
}

internal fun computeNewReleaseAvailableSources(
    enabledSources: List<BookSource>,
    absConfigured: Boolean,
    iaHasManifest: Boolean,
): List<BookSource> = listOf(
    BookSource.LIBRIVOX,
    BookSource.AKNINGA,
    BookSource.INTERNET_ARCHIVE,
    BookSource.ABS_SERVER,
    BookSource.KNIGAVUHE,
).filter { source ->
    source in enabledSources &&
        (source != BookSource.ABS_SERVER || absConfigured) &&
        (source != BookSource.INTERNET_ARCHIVE || iaHasManifest)
}

internal fun newReleasesTargetScope(
    filter: BookSource?,
    feedAvailable: List<BookSource>,
): List<BookSource> = when {
    filter == null -> feedAvailable
    filter in feedAvailable -> listOf(filter)
    else -> emptyList()
}

internal fun newReleaseFilterOptions(
    enabledSources: List<BookSource>,
): List<BookSource?> = listOf(null) + enabledSources

private fun withDerivedTabs(state: DiscoverFeedUiState): DiscoverFeedUiState = state.copy(
    effectiveGlanceTab = effectiveGlanceTab(
        state.selectedGlanceTab,
        chartGlanceTabs(state.chartsEnabled, state.litresEnabled),
    ),
)

private data class ConfigSnapshot(
    val enabledSources: List<BookSource>,
    val absConfigured: Boolean,
    val chartsEnabled: Boolean,
    val litresEnabled: Boolean,
    val market: String,
    val preferredLanguages: List<String>,
)

private data class GenreInputs(
    val savedIds: List<String>,
    val favourites: List<DiscoveryFavourite>,
    val manualSelected: String?,
    val enabledSources: List<BookSource>,
)

private data class GenreRequestKey(
    val genreId: String,
    val sources: List<BookSource>,
)

private data class CanonicalPoolKey(
    val genreId: String,
    val sources: List<BookSource>,
)

private data class CachedCanonicalPool(
    val generation: Long,
    val books: List<Book>,
)

/** Phase A landing-feed state with lazy, independently cancellable module jobs. */
@HiltViewModel
class DiscoverFeedViewModel @Inject constructor(
    private val pools: DiscoverPoolRepository,
    private val discoveryRepository: DiscoveryRepository,
    private val snapshots: RatingSnapshotStore,
    private val settingsRepository: SettingsRepository,
    private val profileStore: DiscoveryProfileStore,
    private val iaAvailability: IaNewReleaseAvailability,
    private val clock: DiscoveryClock,
    private val updateRepository: UpdateRepository,
    private val followRepository: FollowRepository,
    private val followCoverSource: FollowCoverSource,
    private val storedCountSource: StoredUpdateCountSource,
    private val liveRatingLookup: org.readaloud.app.data.repository.LiveRatingLookup = org.readaloud.app.data.repository.NoOpLiveRatingLookup,
) : ViewModel() {

    private val _uiState = MutableStateFlow(DiscoverFeedUiState())
    val uiState: StateFlow<DiscoverFeedUiState> = _uiState.asStateFlow()

    private val moduleJobs = mutableMapOf<String, Job>()
    private val requestedModules = linkedSetOf<String>()
    private var poolGeneration = 0L
    private var nrRequestGen = 0L
    private var lastSnapshotEntries: List<SourceRatingEntry> = emptyList()
    private val indexRebuildMutex = Mutex()
    private val cardEnrichLock = Any()
    private val pendingCardRatings = LinkedHashMap<String, Book>()
    private val attemptedCardKeys = mutableSetOf<String>()
    private var cardEnrichWorkerJob: Job? = null
    private var currentConfig: ConfigSnapshot? = null

    private val manualSelectedGenre = MutableStateFlow<String?>(null)
    private var genreCollectJob: Job? = null
    private var genreJob: Job? = null
    private var genreGeneration = 0L
    private var genreInputKey: GenreRequestKey? = null

    private val canonicalPoolMutexes = ConcurrentHashMap<CanonicalPoolKey, Mutex>()
    private val canonicalPoolCache = ConcurrentHashMap<CanonicalPoolKey, CachedCanonicalPool>()

    private val configFlow = combine(
        settingsRepository.settings,
        profileStore.chartsEnabled,
    ) { settings, chartsEnabled ->
        configSnapshot(settings, chartsEnabled)
    }.distinctUntilChanged()

    private val genreInputsFlow = combine(
        settingsRepository.settings,
        manualSelectedGenre,
    ) { settings, manual ->
        GenreInputs(
            savedIds = settings.discoveryInterestGenreIds.distinct(),
            favourites = settings.discoveryFavourites.distinctBy { it.identity },
            manualSelected = manual,
            enabledSources = DiscoveryScope.enabledSources(settings).distinct().sortedBy { it.ordinal },
        )
    }.distinctUntilChanged()

    init {
        viewModelScope.launch {
            _uiState.map { state -> Triple(state.genreItems, state.newReleasesItems, state.genreLoadedOnce) }
                .distinctUntilChanged()
                .collect { (genreItems, releases, genreLoaded) ->
                    scheduleCardRatingEnrichment(genreItems, releases, genreLoaded)
                }
        }
        startGenreCollector()
        viewModelScope.launch {
            configFlow.collectLatest { cfg -> applyConfig(cfg) }
        }
        viewModelScope.launch {
            combine(
                updateRepository.observeEvents(),
                followRepository.observeFollows(),
                storedCountSource.storedCount(),
            ) { events, follows, total ->
                Triple(events, follows, total)
            }.distinctUntilChanged().collect { (events, follows, total) ->
                val base = selectFollowUpdates(
                    events = events,
                    follows = follows,
                    hasAnyStoredUpdates = total > 0,
                )
                val next = if (base.mode == FollowModuleMode.ROWS) {
                    val covers = try {
                        followCoverSource.coverUrlsFor(base.rows)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        emptyMap()
                    }
                    selectFollowUpdates(
                        events = events,
                        follows = follows,
                        hasAnyStoredUpdates = total > 0,
                        covers = covers,
                    )
                } else {
                    base
                }
                currentCoroutineContext().ensureActive()
                _uiState.update { it.copy(followModule = next) }
            }
        }
    }

    fun selectInterestGenre(id: String) {
        val state = _uiState.value
        if (id !in state.interestGenreIds || DiscoveryGenres.byId(id) == null) return
        manualSelectedGenre.value = id
    }

    fun openInterestSheet() {
        _uiState.update { it.copy(interestSheetOpen = true) }
    }

    fun dismissInterestSheet() {
        _uiState.update { it.copy(interestSheetOpen = false) }
    }

    fun saveInterests(ids: List<String>, favourites: List<DiscoveryFavourite>) {
        viewModelScope.launch {
            settingsRepository.saveDiscoveryInterests(ids, favourites)
            manualSelectedGenre.value = null
            settingsRepository.setDiscoveryInterestSetupDone(true)
            _uiState.update { it.copy(interestSheetOpen = false) }
        }
    }

    private fun startGenreCollector() {
        if (genreCollectJob?.isActive == true) return
        genreCollectJob = viewModelScope.launch {
            genreInputsFlow.collect { input -> applyGenreInputs(input) }
        }
    }

    private fun applyGenreInputs(input: GenreInputs) {
        val activeId = input.manualSelected
            ?.takeIf { it in input.savedIds && DiscoveryGenres.byId(it) != null }
            ?: input.savedIds.firstOrNull { DiscoveryGenres.byId(it) != null }
            ?: "fantasy_scifi"
        val mappedSources = input.enabledSources.filter {
            DiscoveryGenres.action(activeId, it) != null
        }
        val inputKey = GenreRequestKey(activeId, mappedSources)
        val requestChanged = inputKey != genreInputKey
        if (requestChanged) {
            genreGeneration++
            genreJob?.cancel()
            genreInputKey = inputKey
        }

        _uiState.update { state ->
            state.copy(
                interestGenreIds = input.savedIds,
                interestFavourites = input.favourites,
                activeInterestGenreId = activeId,
                activeGenreSources = mappedSources,
                isColdStartInterest = input.savedIds.isEmpty(),
                genreItems = if (mappedSources.isEmpty()) {
                    emptyList()
                } else {
                    state.genreItems.filter { it.source in mappedSources }
                },
                genreLoadedOnce = when {
                    mappedSources.isEmpty() -> true
                    requestChanged -> false
                    else -> state.genreLoadedOnce
                },
            )
        }
        if (mappedSources.isEmpty() || !requestChanged) return

        val generation = genreGeneration
        genreJob = viewModelScope.launch {
            loadGenre(input, inputKey, generation)
        }
    }

    private suspend fun loadGenre(
        input: GenreInputs,
        inputKey: GenreRequestKey,
        generation: Long,
    ) {
        var finalResultEmpty = false
        try {
            discoveryRepository.searchStream(genreQuery(inputKey.genreId, inputKey.sources)).collect { results ->
                currentCoroutineContext().ensureActive()
                if (!genreRequestIsCurrent(inputKey, generation)) return@collect
                finalResultEmpty = results.pendingSources.isEmpty() && results.books.isEmpty()
                _uiState.update { state ->
                    if (genreRequestIsCurrent(inputKey, generation)) {
                        state.copy(genreItems = results.books)
                    } else {
                        state
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            if (!genreRequestIsCurrent(inputKey, generation)) return
            _uiState.update { state ->
                if (genreRequestIsCurrent(inputKey, generation)) {
                    state.copy(genreLoadedOnce = true)
                } else {
                    state
                }
            }

            val classicsSources = input.enabledSources.filter {
                DiscoveryGenres.action("classics", it) != null
            }
            if (finalResultEmpty && input.savedIds.isEmpty() &&
                inputKey.genreId == "fantasy_scifi" && classicsSources.isNotEmpty()
            ) {
                val classics = loadColdClassics(classicsSources, inputKey, generation)
                currentCoroutineContext().ensureActive()
                if (classics.isNotEmpty() && genreRequestIsCurrent(inputKey, generation)) {
                    _uiState.update { state ->
                        if (genreRequestIsCurrent(inputKey, generation)) {
                            state.copy(
                                activeInterestGenreId = "classics",
                                activeGenreSources = classicsSources,
                                genreItems = classics,
                                genreLoadedOnce = true,
                            )
                        } else {
                            state
                        }
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (genreRequestIsCurrent(inputKey, generation)) {
                _uiState.update { state ->
                    if (genreRequestIsCurrent(inputKey, generation)) {
                        state.copy(genreLoadedOnce = true)
                    } else {
                        state
                    }
                }
            }
        }
    }

    private suspend fun loadColdClassics(
        sources: List<BookSource>,
        originalKey: GenreRequestKey,
        generation: Long,
    ): List<Book> {
        var books = emptyList<Book>()
        discoveryRepository.searchStream(genreQuery("classics", sources)).collect { results ->
            currentCoroutineContext().ensureActive()
            if (genreRequestIsCurrent(originalKey, generation) && results.pendingSources.isEmpty()) {
                books = results.books
            }
        }
        currentCoroutineContext().ensureActive()
        return books
    }

    private fun genreQuery(genreId: String, sources: List<BookSource>) = DiscoveryQuery(
        text = "",
        canonicalGenreIds = listOf(genreId),
        sources = sources,
        includeEntities = false,
        page = 0,
    )

    private fun genreRequestIsCurrent(key: GenreRequestKey, generation: Long): Boolean =
        generation == genreGeneration && key == genreInputKey

    fun selectChartsGlanceTab(source: ShelfSource) {
        val current = _uiState.value
        if (source !in chartGlanceTabs(current.chartsEnabled, current.litresEnabled)) return
        _uiState.update { withDerivedTabs(it.copy(selectedGlanceTab = source)) }
    }

    fun selectNewReleasesSourceFilter(source: BookSource?) {
        val current = _uiState.value
        if (source != null && source !in current.enabledSources) return
        val target = newReleasesTargetScope(source, current.newReleasesAvailableSources)
        moduleJobs["new_releases"]?.cancel()
        moduleJobs.remove("new_releases")
        nrRequestGen++
        if (target.isEmpty()) {
            _uiState.update {
                withDerivedTabs(
                    it.copy(
                        newReleasesSourceFilter = source,
                        newReleasesItems = emptyList(),
                        newReleasesLoading = false,
                    ),
                )
            }
            return
        }

        val visibleItems = if (source == null) {
            current.newReleasesItems
        } else {
            current.newReleasesItems.filter { it.source == source }
        }
        _uiState.update {
            withDerivedTabs(
                it.copy(
                    newReleasesSourceFilter = source,
                    newReleasesItems = visibleItems,
                    newReleasesLoading = false,
                ),
            )
        }
        if ("new_releases" in requestedModules) startNewReleasesJob(target)
    }

    fun ensureModuleStarted(moduleKey: String) {
        if (!requestedModules.add(moduleKey)) return
        val cfg = currentConfig ?: return
        if (cfg.enabledSources.isEmpty()) return
        startRequestedModule(moduleKey, cfg)
    }

    private suspend fun applyConfig(cfg: ConfigSnapshot) {
        poolGeneration++
        nrRequestGen++
        moduleJobs.values.forEach { it.cancel() }
        moduleJobs.clear()
        canonicalPoolCache.clear()
        val generation = poolGeneration
        currentConfig = cfg

        val publicSuppressed = cfg.enabledSources.isEmpty()
        val isSourceEnabled: (String) -> Boolean = { pid ->
            when (pid) {
                "AUDIBLE" -> cfg.chartsEnabled && !publicSuppressed
                "APPLE_BOOKS" -> !publicSuppressed
                else -> cfg.enabledSources.any { it.name == pid }
            }
        }
        val openClassicsSources = openClassicsSources(cfg)
        val newAvailable = if (publicSuppressed) {
            emptyList()
        } else {
            computeNewReleaseAvailableSources(
                cfg.enabledSources,
                cfg.absConfigured,
                iaAvailability.hasApprovedCollections(),
            )
        }

        _uiState.update { current ->
            val next = withDerivedTabs(
                current.copy(
                    market = cfg.market,
                    enabledSources = cfg.enabledSources,
                    zeroSourcesEnabled = publicSuppressed,
                    chartsEnabled = cfg.chartsEnabled,
                    litresEnabled = cfg.litresEnabled,
                    audiblePool = if (!cfg.chartsEnabled || publicSuppressed) {
                        emptyList()
                    } else {
                        current.audiblePool
                    },
                    applePool = if (publicSuppressed) emptyList() else current.applePool,
                    litresPool = if (!cfg.litresEnabled || publicSuppressed) {
                        emptyList()
                    } else {
                        current.litresPool
                    },
                    classicsPool = if (publicSuppressed) emptyList() else current.classicsPool,
                    newReleasesItems = current.newReleasesItems.filter { it.source in newAvailable },
                    newReleasesAvailableSources = newAvailable,
                    newReleasesSourceFilter = current.newReleasesSourceFilter.takeIf { filter ->
                        filter == null || filter in cfg.enabledSources
                    },
                    newReleasesLoading = false,
                ),
            )
            next.copy(ratingIndex = buildRatingIndex(next, isSourceEnabled))
        }

        startSnapshotReload(cfg, generation)
        requestedModules.forEach { key ->
            if (!publicSuppressed) startRequestedModule(key, cfg)
        }
    }

    private fun startRequestedModule(moduleKey: String, cfg: ConfigSnapshot) {
        when (moduleKey) {
            "pools" -> startPoolsJob(cfg)
            "genre" -> startGenreCollector()
            "new_releases" -> {
                val target = newReleasesTargetScope(
                    _uiState.value.newReleasesSourceFilter,
                    _uiState.value.newReleasesAvailableSources,
                )
                if (target.isNotEmpty()) {
                    startNewReleasesJob(target)
                } else {
                    _uiState.update {
                        withDerivedTabs(it.copy(newReleasesItems = emptyList(), newReleasesLoading = false))
                    }
                }
            }
        }
    }

    private fun startSnapshotReload(cfg: ConfigSnapshot, generation: Long) {
        moduleJobs["snapshots"] = viewModelScope.launch {
            try {
                snapshots.maybePurgeExpired()
                val fresh = snapshots.freshForProviders(marketsFor(cfg))
                if (generation != poolGeneration) return@launch
                currentCoroutineContext().ensureActive()
                indexRebuildMutex.withLock {
                    if (generation != poolGeneration) return@withLock
                    currentCoroutineContext().ensureActive()
                    lastSnapshotEntries = fresh
                    _uiState.update { state ->
                        if (generation != poolGeneration) {
                            state
                        } else {
                            withDerivedTabs(state.copy(ratingIndex = buildRatingIndex(state)))
                        }
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Local snapshots are optional; pools and M9 remain independent.
            }
        }
    }

    private fun startPoolsJob(cfg: ConfigSnapshot) {
        val generation = poolGeneration
        val openClassicsSources = openClassicsSources(cfg)
        moduleJobs["pools"] = viewModelScope.launch {
            coroutineScope {
                launch {
                    poolFailureIsolated {
                        if (cfg.chartsEnabled && cfg.enabledSources.isNotEmpty()) {
                            val rows = pools.audibleNative(cfg.market)
                            if (generation != poolGeneration) return@poolFailureIsolated
                            currentCoroutineContext().ensureActive()
                            _uiState.update { withDerivedTabs(it.copy(audiblePool = rows)) }
                            rebuildRatingIndex(generation)
                            savePoolSnapshots(
                                poolCandidates(cfg.market, audibleRows = rows),
                            )
                        }
                    }
                }
                launch {
                    poolFailureIsolated {
                        if (cfg.enabledSources.isNotEmpty()) {
                            val listings = pools.appleRatings(cfg.market)
                            if (generation != poolGeneration) return@poolFailureIsolated
                            currentCoroutineContext().ensureActive()
                            _uiState.update { withDerivedTabs(it.copy(applePool = listings)) }
                            rebuildRatingIndex(generation)
                            savePoolSnapshots(
                                poolCandidates(cfg.market, appleListings = listings),
                            )
                        }
                    }
                }
                launch {
                    poolFailureIsolated {
                        if (cfg.litresEnabled && cfg.enabledSources.isNotEmpty()) {
                            val page = pools.litresPopularFree(0)
                            if (generation != poolGeneration) return@poolFailureIsolated
                            currentCoroutineContext().ensureActive()
                            _uiState.update { withDerivedTabs(it.copy(litresPool = page.books)) }
                            rebuildRatingIndex(generation)
                            savePoolSnapshots(
                                poolCandidates(cfg.market, litresBooks = page.books),
                            )
                        }
                    }
                }
                launch {
                    poolFailureIsolated {
                        if (openClassicsSources.isNotEmpty() && cfg.enabledSources.isNotEmpty()) {
                            val books = canonicalGenrePool(
                                genreId = "classics",
                                sources = openClassicsSources,
                                generation = generation,
                            )
                            if (generation != poolGeneration) return@poolFailureIsolated
                            currentCoroutineContext().ensureActive()
                            _uiState.update { withDerivedTabs(it.copy(classicsPool = books)) }
                            rebuildRatingIndex(generation)
                            savePoolSnapshots(poolCandidates(cfg.market, extraBooks = books))
                        }
                    }
                }
            }
        }
    }

    private suspend fun poolFailureIsolated(block: suspend () -> Unit) {
        try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // A provider failure leaves its previous pool in place and cannot
            // cancel any of the three sibling loads.
        }
    }

    private suspend fun canonicalGenrePool(
        genreId: String,
        sources: List<BookSource>,
        generation: Long,
    ): List<Book> {
        if (sources.isEmpty()) return emptyList()
        val key = CanonicalPoolKey(genreId, sources.sortedBy { it.ordinal })
        canonicalPoolCache[key]?.let { cached ->
            if (cached.generation == generation && cached.books.isNotEmpty()) return cached.books
        }
        return canonicalPoolMutexes.computeIfAbsent(key) { Mutex() }.withLock {
            canonicalPoolCache[key]?.let { cached ->
                if (cached.generation == generation && cached.books.isNotEmpty()) {
                    return@withLock cached.books
                }
            }
            val result = discoveryRepository.search(
                DiscoveryQuery(
                    text = "",
                    canonicalGenreIds = listOf(genreId),
                    sources = sources,
                    includeEntities = false,
                    page = 0,
                ),
            )
            currentCoroutineContext().ensureActive()
            if (generation == poolGeneration && result.books.isNotEmpty()) {
                canonicalPoolCache[key] = CachedCanonicalPool(generation, result.books)
            }
            result.books
        }
    }

    private fun startNewReleasesJob(targetSources: List<BookSource>) {
        if (targetSources.isEmpty()) return
        moduleJobs["new_releases"]?.cancel()
        val requestGeneration = ++nrRequestGen
        _uiState.update { withDerivedTabs(it.copy(newReleasesLoading = true)) }
        moduleJobs["new_releases"] = viewModelScope.launch {
            try {
                val result = discoveryRepository.search(
                    DiscoveryQuery(
                        text = "",
                        sources = targetSources,
                        includeEntities = false,
                        page = 0,
                    ),
                )
                if (requestGeneration != nrRequestGen) return@launch
                currentCoroutineContext().ensureActive()
                _uiState.update {
                    withDerivedTabs(
                        it.copy(
                            newReleasesItems = result.books,
                            newReleasesLoading = false,
                        ),
                    )
                }
                coroutineScope {
                    launch { persistNewReleaseRatings(requestGeneration, result.books) }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (requestGeneration == nrRequestGen) {
                    _uiState.update { withDerivedTabs(it.copy(newReleasesLoading = false)) }
                }
            }
        }
    }

    private suspend fun persistNewReleaseRatings(requestGeneration: Long, books: List<Book>) {
        try {
            val entries = poolCandidates(_uiState.value.market, extraBooks = books)
                .map { it.copy(rankFreshness = RANK_SNAPSHOT_DEFAULT) }
            if (entries.isNotEmpty()) snapshots.save(entries)
            if (requestGeneration != nrRequestGen) return
            currentCoroutineContext().ensureActive()
            if (entries.isNotEmpty()) {
                lastSnapshotEntries = (lastSnapshotEntries + entries).distinct()
                rebuildRatingIndex(poolGeneration)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Feed content remains usable when snapshot persistence is unavailable.
        }
    }

    private suspend fun savePoolSnapshots(entries: List<SourceRatingEntry>) {
        if (entries.isEmpty()) return
        snapshots.save(entries.map { it.copy(rankFreshness = RANK_SNAPSHOT_DEFAULT) })
    }

    private suspend fun rebuildRatingIndex(generation: Long) {
        indexRebuildMutex.withLock {
            if (generation != poolGeneration) return@withLock
            currentCoroutineContext().ensureActive()
            _uiState.update { state ->
                if (generation == poolGeneration) {
                    withDerivedTabs(state.copy(ratingIndex = buildRatingIndex(state)))
                } else {
                    state
                }
            }
        }
    }

    private fun scheduleCardRatingEnrichment(
        genreItems: List<Book>,
        releases: List<Book>,
        genreLoaded: Boolean,
    ) {
        val state = _uiState.value
        val market = state.market
        val index = state.ratingIndex
        val sources = (if (genreLoaded) genreItems else emptyList()) +
            (if (state.zeroSourcesEnabled) emptyList() else releases)
        var added = false
        synchronized(cardEnrichLock) {
            for (book in sources) {
                if (book.source == BookSource.ABS_SERVER || book.source == BookSource.YOUTUBE ||
                    book.title.isBlank() || book.author.isNullOrBlank() || index.resolveBook(book) != null
                ) continue
                val key = poolGeneration.toString() + "@" + market + "|" + cardRatingBookKey(book)
                if (key in attemptedCardKeys) continue
                attemptedCardKeys += key
                pendingCardRatings[key] = book
                added = true
            }
        }
        if (added && cardEnrichWorkerJob?.isActive != true) {
            cardEnrichWorkerJob = viewModelScope.launch {
                while (true) {
                    val batch: List<Book> = synchronized(cardEnrichLock) {
                        pendingCardRatings.entries.take(24).map { it.key }
                            .mapNotNull { k -> pendingCardRatings.remove(k) }
                    }
                    if (batch.isEmpty()) break
                    val current = _uiState.value
                    val found = resolveMissingCardWorkRatings(
                        books = batch,
                        index = current.ratingIndex,
                        lookup = liveRatingLookup,
                        market = current.market,
                        audibleAllowed = current.chartsEnabled && !current.zeroSourcesEnabled,
                    )
                    if (found.isNotEmpty()) {
                        lastSnapshotEntries = (lastSnapshotEntries + found).distinct()
                        rebuildRatingIndex(poolGeneration)
                        try {
                            snapshots.save(found.map { it.copy(rankFreshness = RANK_SNAPSHOT_DEFAULT) })
                        } catch (_: Exception) {
                            // Cache persistence failure never blocks in-memory display.
                        }
                    }
                }
            }
        }
    }

    private fun buildRatingIndex(
        state: DiscoverFeedUiState,
        sourceEnabled: ((String) -> Boolean)? = null,
    ): RatingIndex {
        val isEnabled = sourceEnabled ?: { providerId: String ->
            when (providerId) {
                "AUDIBLE" -> state.chartsEnabled && !state.zeroSourcesEnabled
                "APPLE_BOOKS" -> !state.zeroSourcesEnabled
                else -> state.enabledSources.any { it.name == providerId }
            }
        }
        val extraBooks = (state.classicsPool + state.newReleasesItems + state.genreItems)
            .distinctBy { it.source to it.id }
        return RatingIndex.build(
            buildRatingCandidates(
                audibleRows = state.audiblePool,
                appleListings = state.applePool,
                litresBooks = state.litresPool,
                extraBooks = extraBooks,
                snapshotEntries = lastSnapshotEntries.filter { isEnabled(it.providerId) },
                market = state.market,
                isSourceEnabled = isEnabled,
                litresLabel = defaultProviderBrandLabel(BookSource.LITRES.name, "RU"),
                audiosNowEpochMs = clock.nowEpochMs(),
            ),
        )
    }

    private fun poolCandidates(
        market: String,
        audibleRows: List<PopularRanking.Ranked.ChartRanked> = emptyList(),
        appleListings: List<ExternalListing> = emptyList(),
        litresBooks: List<Book> = emptyList(),
        extraBooks: List<Book> = emptyList(),
    ): List<SourceRatingEntry> = buildRatingCandidates(
        audibleRows = audibleRows,
        appleListings = appleListings,
        litresBooks = litresBooks,
        extraBooks = extraBooks,
        snapshotEntries = emptyList(),
        market = market,
        isSourceEnabled = { true },
        litresLabel = defaultProviderBrandLabel(BookSource.LITRES.name, "RU"),
        audiosNowEpochMs = clock.nowEpochMs(),
    )

    private fun marketsFor(cfg: ConfigSnapshot): Map<String, Set<String>> = buildMap {
        if (cfg.enabledSources.isNotEmpty()) {
            if (cfg.chartsEnabled) put(ExternalProviderId.AUDIBLE.name, setOf(cfg.market))
            put(ExternalProviderId.APPLE_BOOKS.name, setOf(cfg.market))
            if (BookSource.LITRES in cfg.enabledSources) put(BookSource.LITRES.name, setOf("RU"))
            if (BookSource.AKNINGA in cfg.enabledSources) put(BookSource.AKNINGA.name, setOf("RU"))
            if (BookSource.KNIGAVUHE in cfg.enabledSources) {
                put(BookSource.KNIGAVUHE.name, setOf("RU"))
            }
        }
    }

    private fun openClassicsSources(cfg: ConfigSnapshot): List<BookSource> =
        openClassicsSourcesFor(cfg.enabledSources)

    private fun configSnapshot(settings: AppSettings, chartsEnabled: Boolean): ConfigSnapshot {
        val enabledSources = DiscoveryScope.enabledSources(settings)
        val code = Storefronts.resolve(settings.discoveryStorefront, Locale.getDefault().country).code
        return ConfigSnapshot(
            enabledSources = enabledSources,
            absConfigured = settings.absUrl.isNotBlank(),
            chartsEnabled = chartsEnabled,
            litresEnabled = BookSource.LITRES in enabledSources,
            market = if (code in setOf("US", "GB")) code else "US",
            preferredLanguages = settings.preferredLanguages,
        )
    }
}
