// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.DiscoveryFocus
import org.readaloud.app.domain.model.DiscoveryGenres
import org.readaloud.app.domain.model.DiscoveryMode
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.DurationFacet
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.ListeningFacet
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.SavedSearchQuery
import org.readaloud.app.domain.model.mergePageOutcomes
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.ExpandedDiscoveryRepository
import org.readaloud.app.domain.repository.SavedSearchRepository
import org.readaloud.app.domain.repository.SettingsRepository
import java.io.IOException
import javax.inject.Inject

/** Common state restored by public Results entry points and by returning to Landing. */
private fun SearchUiState.withNavigationDefaults(): SearchUiState = copy(
    sourceScope = emptyList(),
    durationFacet = DurationFacet.ANY,
    listeningFacet = ListeningFacet.ANY,
    narrationFacet = null,
    languageMode = LanguageFacetMode.PREFERRED,
    languageSelected = emptyList(),
    sortFacet = DiscoverySort.RELEVANCE,
    iaAudioType = IaAudioType.ALL,
    focus = DiscoveryFocus.ALL,
    discoveryMode = DiscoveryMode.AVAILABLE,
    expandedWorks = emptyList(),
    expandedFailed = false,
    entityBrowseKind = null,
    errorKind = null,
    query = "",
    activeGenres = emptySet(),
    activeCanonicalGenreIds = emptySet(),
)

internal fun mappedSourcesForCanonicalIds(
    ids: Set<String>,
    enabledSources: List<BookSource>,
): List<BookSource> = enabledSources.filter { source ->
    ids.any { id -> DiscoveryGenres.action(id, source) != null }
}

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val settingsRepository: SettingsRepository,
    private val savedSearchRepository: SavedSearchRepository,
    private val entitySearchRepository: EntitySearchRepository,
    private val discoveryRepository: DiscoveryRepository,
    private val expandedDiscoveryRepository: ExpandedDiscoveryRepository,
    private val externalSearchOrchestrator: org.readaloud.app.data.repository.ExternalSearchOrchestrator,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    /** The federated execution path: query building and page fetches. */
    private val session = SearchSession(
        discoveryRepository = discoveryRepository,
        entitySearchRepository = entitySearchRepository,
        settingsRepository = settingsRepository,
    )

    /** Expanded-discovery consent gates and the external metadata query. */
    private val expansion = SearchExpansionController(
        state = _uiState,
        session = session,
        settingsRepository = settingsRepository,
        expandedDiscoveryRepository = expandedDiscoveryRepository,
    )

    /**
     * External submitted-search stream (discovery design section 3): only
     * [onSearchSubmitted] feeds it a token; typing, genres, saved-search
     * replay and internal navigation never reach it.
     */
    private val externalSearch = ExternalSearchController(
        scope = viewModelScope,
        state = _uiState,
        orchestrator = externalSearchOrchestrator,
        settingsRepository = settingsRepository,
        deviceCountry = { java.util.Locale.getDefault().country },
    )

    /** Last seen global external-search switch (the OFF flip clears results). */
    private var externalPolicy: Pair<Set<org.readaloud.app.domain.model.ExternalProviderId>, String>? = null

    private var searchJob: Job? = null
    private var genreOptionsJob: Job? = null
    private var currentPage = 0

    /**
     * F7.2 (review round 3, major 5): the per-source cursors the ViewModel
     * owns - taken from every landed page's continuations and passed back on
     * the next append. The repository is stateless; this map is the session.
     */
    private var sourceCursors: Map<BookSource, String> = emptyMap()

    /**
     * B3 generation guard: bumped by every retirePagination (new query,
     * facet change, close). A stream collection started under generation N
     * drops any emission that arrives after N changed - no stale emission
     * lands even if cancellation is slow.
     */
    private var discoveryGeneration = 0L

    /**
     * Review round 4, item 5: the query whose results are ON SCREEN. Every
     * append continues THIS query - never the text a debounce is still
     * holding - so a load-more fired during the 300ms window cannot fetch
     * the new text at page N+1 with the old cursors onto the old list.
     */
    private var landedQuery: DiscoveryQuery? = null

    /**
     * The expanded-discovery run lives in its own job (F7.10 review): it is
     * cancelled wherever a new search replaces [searchJob], so a stale
     * expansion never lands under a newer query.
     */
    private var expansionJob: Job? = null

    /**
     * The query text the running expanded search belongs to, captured at tap
     * time. `runExpansion` refuses to run (and the page-0 auto-refresh only
     * refreshes) when the on-screen query has moved on.
     */
    private var expandedText: String? = null

    private var sourceInitialized = false
    private var seriesLookupOpened = false
    /**
     * Discovery signature: the enabled list plus the server URL. A reconfigured
     * server changes what the same enabled list resolves to, so the feed must
     * re-run on either change (design 4.1).
     */
    private var lastDiscoverySig: Pair<List<BookSource>, String>? = null

    init {
        viewModelScope.launch {
            bookRepository.getBookmarks()
                .collect { books ->
                    _uiState.update { it.copy(bookmarkedKeys = books.map { b -> SearchUiState.bookmarkKey(b) }.toSet()) }
                }
        }
        // Initial source: the first ENABLED source (unified catalogue design
        // 4.1; the legacy preferred-source resolution is retired). The dropdown
        // and browse respect enablement; with zero sources nothing is queried.
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                val enabled = DiscoveryScope.enabledSources(settings)
                val first = !sourceInitialized
                if (first) sourceInitialized = true
                // State updates BEFORE any load/retry: the load guards read
                // zeroSourcesEnabled, and a stale flag would swallow the run
                // (re-enabling sources must always restore the feed).
                _uiState.update {
                    it.copy(
                        source = if (first) enabled.firstOrNull() ?: it.source else it.source,
                        serverConfigured = settings.absUrl.isNotBlank(),
                        enabledSources = enabled,
                        zeroSourcesEnabled = enabled.isEmpty(),
                    )
                }
                val sig = enabled to settings.absUrl
                // The global external switch turning OFF clears any external
                // column at once (design 3); turning ON never auto-queries.
                val policy = settings.searchProviders.filterTo(mutableSetOf()) { settings.searchExternalServices } to
                    ExternalSearchController.resolveStorefront(settings, java.util.Locale.getDefault().country)
                if (externalPolicy != null && externalPolicy != policy) externalSearch.retire(resetScope = false)
                externalPolicy = policy
                if (sig != lastDiscoverySig) {
                    lastDiscoverySig = sig
                    // Neither provider lookup may hold up the settings collector.
                    // A subsequent scope change cancels work for the old scope.
                    if (!first || searchJob == null) retry()
                    genreOptionsJob?.cancel()
                    genreOptionsJob = viewModelScope.launch { refreshGenreOptions(enabled) }
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(browseSort = settings.browseSort) }
            }
        }
    }

    /**
     * Refreshes the genre chip vocabulary. The fetch runs OUTSIDE the state
     * update (F7.0 review): `update` is a compare-and-set retry loop, so a
     * suspend call inside the lambda would re-run the ABS request on every
     * concurrent state change.
     */
    private suspend fun refreshGenreOptions(enabled: List<BookSource>) {
        val options = session.genreOptions(enabled)
        _uiState.update { it.copy(genreOptions = options) }
    }

    fun onSearchOpened() {
        pendingSearchFocus = true
        _uiState.update { it.copy(searchVisible = true) }
    }

    /**
     * One-shot focus request. The top bar consumes it when the field enters
     * composition right after the icon tap; re-entering the screen (returning
     * from detail/player) must NOT re-focus, or the soft keyboard would pop up
     * and cover the mini-player / bottom bar.
     */
    private var pendingSearchFocus = false

    fun consumeSearchFocus(): Boolean {
        val v = pendingSearchFocus
        pendingSearchFocus = false
        return v
    }

    /** Closes the legacy field and returns to the unfiltered browse list. */
    fun closeSearch() {
        // Review round 6, item 4: the close relaunches the browse feed - the
        // same page-0 retire rule applies.
        retirePagination()
        searchJob?.cancel()
        expansionJob?.cancel()
        // Closing keeps the active query as a recent (autocomplete v1).
        recordRecentQuery(_uiState.value.query)
        _uiState.update {
            it.copy(
                searchVisible = false,
                page = DiscoverPage.LANDING,
                entityBrowseKind = null,
                privateOrigin = false,
                sourceScope = if (it.privateOrigin) emptyList() else it.sourceScope,
                query = "",
                activeGenres = emptySet(),
                activeCanonicalGenreIds = emptySet(),
                entityResults = null,
                // H18: closing the search resets the expanded mode - metadata
                // from an earlier query never outlives its query.
                discoveryMode = DiscoveryMode.AVAILABLE,
                expandedWorks = emptyList(),
                expandedFailed = false,
                // H19: blank query resets the focus to ALL.
                focus = DiscoveryFocus.ALL,
            )
        }
        expandedText = null
        searchJob = viewModelScope.launch { loadNewReleases() }
    }

    /**
     * Returns to the public Discover landing without launching a new browse
     * feed or leaving stale Results loading/error state on the landing page.
     * Private origin exits through [closeSearch] so its ABS-only scope is reset.
     */
    fun backToLanding() {
        if (_uiState.value.privateOrigin) {
            closeSearch()
            return
        }
        retirePagination()
        searchJob?.cancel()
        expansionJob?.cancel()
        recordRecentQuery(_uiState.value.query)
        externalSearch.retire()
        _uiState.update {
            it.withNavigationDefaults().copy(
                page = DiscoverPage.LANDING,
                searchVisible = false,
                entityResults = null,
                books = emptyList(),
                status = SearchStatus.Idle,
                pageComplete = true,
                outcomes = emptyList(),
                scopeNote = null,
                coverageNote = null,
                resultsCached = false,
                resultsFromCache = false,
                partialSources = false,
            )
        }
        expandedText = null
    }

    fun openCategories() {
        if (_uiState.value.privateOrigin) return
        _uiState.update {
            it.copy(page = DiscoverPage.CATEGORIES, entityBrowseKind = null, errorKind = null)
        }
    }

    fun openEntityBrowse(kind: EntityBrowseKind) {
        if (_uiState.value.privateOrigin) return
        _uiState.update {
            it.copy(page = DiscoverPage.ENTITY_BROWSE, entityBrowseKind = kind)
        }
    }

    /** Runs an entity directory query in public Results focused on the chosen entity kind. */
    fun openEntityBrowseResults(kind: EntityBrowseKind, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || _uiState.value.privateOrigin) return
        openWith(query = trimmed)
        _uiState.update {
            it.copy(focus = entityBrowseFocus(kind), page = DiscoverPage.RESULTS, entityBrowseKind = null)
        }
    }

    private fun entityBrowseFocus(kind: EntityBrowseKind): DiscoveryFocus = when (kind) {
        EntityBrowseKind.SERIES -> DiscoveryFocus.SERIES
        EntityBrowseKind.AUTHORS -> DiscoveryFocus.AUTHORS
        EntityBrowseKind.NARRATORS -> DiscoveryFocus.NARRATORS
    }

    fun onBrowseSortSelected(sort: BrowseSort) {
        if (_uiState.value.browseSort == sort) return
        viewModelScope.launch { settingsRepository.setBrowseSort(sort) }
    }

    fun onQueryChanged(text: String) {
        retirePagination()
        // Text search wins over genre selection. A user text change also
        // resets the expanded mode (H18): metadata-only results belong to
        // the text they were found with - and a blank query resets the
        // focus to ALL (H19).
        _uiState.update {
            it.copy(
                query = text,
                page = if (text.isNotBlank() || it.privateOrigin) DiscoverPage.RESULTS else DiscoverPage.LANDING,
                entityBrowseKind = null,
                activeGenres = emptySet(),
                activeCanonicalGenreIds = emptySet(),
                errorKind = null,
                discoveryMode = DiscoveryMode.AVAILABLE,
                expandedWorks = emptyList(),
                expandedFailed = false,
                focus = if (text.isBlank()) DiscoveryFocus.ALL else it.focus,
                // Review round 4, item 5: during the debounce there is no
                // landed pagination to continue - a load-more fired in this
                // window must not fetch the NEW text at page N+1.
                canLoadMore = false,
            )
        }
        searchJob?.cancel()
        expansionJob?.cancel()
        // Debounced typing never queries external providers (design 3/E06);
        // a superseded query retires the previous external column outright.
        searchJob = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            externalSearch.retire()
            if (text.isBlank()) {
                loadNewReleases()
            } else {
                search(text.trim())
            }
        }
    }

    fun onSearchSubmitted() {
        retirePagination()
        searchJob?.cancel()
        expansionJob?.cancel()
        val state = _uiState.value
        val query = state.query.trim()
        recordRecentQuery(query)
        _uiState.update { it.copy(page = DiscoverPage.RESULTS, entityBrowseKind = null) }
        // Tracked like every other search launch (F7.10 review).
        searchJob = viewModelScope.launch {
            if (query.isBlank()) {
                loadNewReleases()
            } else {
                search(query)
            }
        }
        // External submitted-search stream (discovery design section 3):
        // ONLY this explicit submission constructs the token. The disclosure
        // (first eligible submission) holds the external call until answered.
        if (query.isNotBlank() && !state.privateOrigin) {
            viewModelScope.launch {
                val settings = settingsRepository.settings.first()
                if (_uiState.value.query.trim() != query || _uiState.value.privateOrigin) return@launch
                externalSearch.onSubmitted(
                    org.readaloud.app.domain.model.SubmittedQueryToken.of(
                        query,
                        ExternalSearchController.resolveStorefront(settings, java.util.Locale.getDefault().country),
                    ),
                )
            }
        }
    }

    // --- External stream handlers (UI callbacks; no query text leaves here). ---

    fun onExternalDisclosureAccept() = externalSearch.onDisclosureAccept()
    fun onExternalDisclosureConnectedOnly() = externalSearch.onDisclosureConnectedOnly()
    fun onExternalDisclosureDismiss() = externalSearch.onDisclosureDismiss()
    fun onExternalScopeChanged(connectedOnly: Boolean) = externalSearch.setConnectedOnly(connectedOnly)
    fun retryExternalSearch() = externalSearch.retryExternal()

    /**
     * F7.10 entry point for cross-screen hand-offs (Home genre taps, series
     * Find Book, work Find audiobook): resets the transient session - scope,
     * language, sort, focus - and opens the field with a query or a selected
     * genre. A genre SELECTS (never toggles): a Home chip handed off twice
     * must not switch itself off.
     */
    fun openWith(
        query: String? = null,
        genre: String? = null,
        privateOrigin: Boolean = false,
        scopedSources: List<BookSource> = emptyList(),
        canonicalGenreId: String? = null,
    ) {
        retirePagination()
        sourceInitialized = true
        searchJob?.cancel()
        expansionJob?.cancel()
        // Internal navigation never reaches external providers (design 3):
        // the previous query's external column is retired, nothing is queried.
        externalSearch.retire()
        val canonicalIds = if (canonicalGenreId != null && canonicalGenreId.isNotBlank()) {
            setOf(canonicalGenreId)
        } else {
            emptySet()
        }
        val genres = if (canonicalIds.isEmpty() && genre != null && genre.isNotBlank()) {
            setOf(genre)
        } else {
            emptySet()
        }
        val text = query.orEmpty()
        _uiState.update {
            it.withNavigationDefaults().copy(
                searchVisible = true,
                page = if (
                    privateOrigin || text.isNotBlank() || genres.isNotEmpty() ||
                    canonicalIds.isNotEmpty() || scopedSources.isNotEmpty()
                ) {
                    DiscoverPage.RESULTS
                } else {
                    DiscoverPage.LANDING
                },
                sourceScope = if (privateOrigin) listOf(BookSource.ABS_SERVER) else scopedSources,
                durationFacet = DurationFacet.ANY,
                privateOrigin = privateOrigin,
                showPrivateScopeConfirm = false,
                query = if (genres.isEmpty() && canonicalIds.isEmpty()) text else "",
                activeGenres = genres,
                activeCanonicalGenreIds = canonicalIds,
            )
        }
        searchJob = viewModelScope.launch {
            when {
                canonicalIds.isNotEmpty() -> searchCanonicalGenres(canonicalIds.toList(), page = 0, append = false)
                genres.isNotEmpty() -> searchGenres(genres.toList(), page = 0, append = false)
                text.isNotBlank() -> search(text.trim())
                else -> loadNewReleases()
            }
        }
    }

    /** Opens one idle discovery feed narrowed by duration and optional source scope. */
    fun openDurationResults(facet: DurationFacet, scopedSources: List<BookSource>) {
        if (facet == DurationFacet.ANY) {
            openWith(scopedSources = scopedSources)
            return
        }
        retirePagination()
        sourceInitialized = true
        searchJob?.cancel()
        expansionJob?.cancel()
        externalSearch.retire()
        _uiState.update {
            it.withNavigationDefaults().copy(
                searchVisible = true,
                page = DiscoverPage.RESULTS,
                sourceScope = scopedSources,
                durationFacet = facet,
                privateOrigin = false,
                showPrivateScopeConfirm = false,
            )
        }
        searchJob = viewModelScope.launch { loadNewReleases() }
    }

    /** Opens one canonical-genre query without mixing in raw provider genre tokens. */
    fun openCanonicalGenres(ids: Set<String>, scopedSources: List<BookSource> = emptyList()) {
        val cleanIds = ids.filter { it.isNotBlank() }.toSet()
        if (cleanIds.isEmpty()) {
            openWith(scopedSources = scopedSources)
            return
        }
        val canonicalOrder = DiscoveryGenres.ALL.map { it.id }
        val orderedIds = canonicalOrder.filter { it in cleanIds } +
            cleanIds.filterNot { it in canonicalOrder }.sorted()

        retirePagination()
        sourceInitialized = true
        searchJob?.cancel()
        expansionJob?.cancel()
        externalSearch.retire()
        _uiState.update {
            it.withNavigationDefaults().copy(
                searchVisible = true,
                page = DiscoverPage.RESULTS,
                sourceScope = scopedSources,
                activeCanonicalGenreIds = orderedIds.toSet(),
                privateOrigin = false,
                showPrivateScopeConfirm = false,
            )
        }
        searchJob = viewModelScope.launch {
            searchCanonicalGenres(orderedIds, page = 0, append = false)
        }
    }

    fun openSeriesLookup(query: String, source: BookSource) {
        if (seriesLookupOpened || query.isBlank()) return
        seriesLookupOpened = true
        openWith(query = query, privateOrigin = source == BookSource.ABS_SERVER, scopedSources = listOf(source))
    }

    /** Dispatches only the one query and recipients confirmed in the consent dialog. */
    fun approvePrivateLookup(text: String, recipients: Set<BookSource>) {
        val state = _uiState.value
        if (!state.privateOrigin || state.query.trim() != text || text.isBlank() ||
            recipients.isEmpty() || BookSource.ABS_SERVER in recipients ||
            !state.enabledSources.containsAll(recipients)
        ) return

        retirePagination()
        searchJob?.cancel()
        expansionJob?.cancel()
        expandedText = null
        _uiState.update {
            it.copy(publicLookupInProgress = true, discoveryMode = DiscoveryMode.AVAILABLE)
        }
        val generation = discoveryGeneration
        searchJob = viewModelScope.launch {
            try {
                val query = session.baseQuery(state, text = text).copy(
                    sources = recipients.toList(),
                    focus = DiscoveryFocus.BOOKS,
                    mode = DiscoveryMode.AVAILABLE,
                    includeEntities = false,
                )
                if (generation == discoveryGeneration) {
                    runDiscovery(query, page = 0, append = false, allowPagination = false)
                }
            } finally {
                if (generation == discoveryGeneration) {
                    _uiState.update { it.copy(publicLookupInProgress = false) }
                }
            }
        }
    }

    fun onGenreToggled(genre: String) {
        retirePagination()
        searchJob?.cancel()
        expansionJob?.cancel()
        // Genre mode is internal navigation: no external query (design 3).
        externalSearch.retire()
        val current = _uiState.value.activeGenres
        val updated = if (genre in current) current - genre else current + genre
        _uiState.update {
            it.copy(
                activeGenres = updated,
                activeCanonicalGenreIds = emptySet(),
                page = if (updated.isNotEmpty() || it.privateOrigin) DiscoverPage.RESULTS else it.page,
                entityBrowseKind = null,
                query = "",
                errorKind = null,
                // H19: genre mode starts in the ALL focus. H18 parity (F7.10
                // review): the text (and with it any expanded results) is
                // gone, so the expanded mode resets too.
                discoveryMode = DiscoveryMode.AVAILABLE,
                expandedWorks = emptyList(),
                expandedFailed = false,
                focus = if (updated.isNotEmpty()) DiscoveryFocus.ALL else it.focus,
            )
        }
        expandedText = null
        searchJob = viewModelScope.launch {
            if (updated.isEmpty()) {
                loadNewReleases()
            } else {
                searchGenres(updated.toList(), page = 0, append = false)
            }
        }
    }

    /**
     * Canonical genre mode (DiscoveryGenres IDs): mirrors [onGenreToggled]
     * (toggles membership, resets mode/focus, retires pagination), never
     * mixes with legacy raw provider tokens in [SearchUiState.activeGenres].
     */
    fun onCanonicalGenreToggled(genreId: String) {
        retirePagination()
        searchJob?.cancel()
        expansionJob?.cancel()
        externalSearch.retire()
        val current = _uiState.value.activeCanonicalGenreIds
        val updated = if (genreId in current) current - genreId else current + genreId
        _uiState.update {
            it.copy(
                activeCanonicalGenreIds = updated,
                activeGenres = emptySet(),
                page = if (updated.isNotEmpty() || it.privateOrigin) DiscoverPage.RESULTS else it.page,
                entityBrowseKind = null,
                query = "",
                errorKind = null,
                discoveryMode = DiscoveryMode.AVAILABLE,
                expandedWorks = emptyList(),
                expandedFailed = false,
                focus = if (updated.isNotEmpty()) DiscoveryFocus.ALL else it.focus,
            )
        }
        expandedText = null
        searchJob = viewModelScope.launch {
            if (updated.isEmpty()) {
                loadNewReleases()
            } else {
                searchCanonicalGenres(updated.toList(), page = 0, append = false)
            }
        }
    }

    /**
     * Saves the active query (text, source, genres, sort, facets, narration,
     * focus, IA audio type, mode) as a saved search (M35: a genre-only search
     * saves too). The saved search stores the query, never a frozen result
     * list.
     */
    fun saveCurrentSearch(name: String) {
        val state = _uiState.value
        if (state.query.isBlank() && state.activeGenres.isEmpty() && state.activeCanonicalGenreIds.isEmpty()) return
        viewModelScope.launch {
            savedSearchRepository.save(
                name = name,
                query = SavedSearchMapper.toQuery(state),
            )
        }
    }

    /**
     * Rerun a saved query (design 8): the saved search restores its effective
     * semantics through the ONE mapper - text or genres, scope, language,
     * narration, focus, IA audio type, facets, sort and mode. Text and mode
     * land together (B10), so an expanded saved search comes back expanded;
     * the search is dispatched directly (never through [onQueryChanged],
     * whose user path resets the mode).
     */
    fun onRerunSavedQuery(query: SavedSearchQuery) {
        retirePagination()
        sourceInitialized = true
        externalSearch.retire()
        _uiState.update { state ->
            SavedSearchMapper.stateUpdate(query)(state).copy(
                page = DiscoverPage.RESULTS,
                entityBrowseKind = null,
            )
        }
        searchJob?.cancel()
        expansionJob?.cancel()
        // B10 + F7.10 review: an expanded rerun belongs to the restored text.
        expandedText = query.text.trim().takeIf { it.isNotEmpty() }
        searchJob = viewModelScope.launch {
            when {
                query.canonicalGenreIds.isNotEmpty() ->
                    searchCanonicalGenres(query.canonicalGenreIds, page = 0, append = false)
                query.genres.isNotEmpty() ->
                    searchGenres(query.genres.toList(), page = 0, append = false)
                query.text.isNotBlank() -> search(query.text.trim())
                else -> loadNewReleases()
            }
        }
    }

    /**
     * Transient source scope (design 5.3): replaces the retired default-source
     * choice. An explicit scope intersects with enablement in the repository;
     * reset returns to all enabled sources.
     */
    fun onSourceSelected(source: BookSource) {
        if (_uiState.value.privateOrigin) return
        sourceInitialized = true
        _uiState.update {
            it.copy(
                sourceScope = listOf(source),
                activeGenres = emptySet(),
                activeCanonicalGenreIds = emptySet(),
            )
        }
        retry()
    }

    /** Filter-sheet source facet: include/exclude one enabled source. */
    fun onSourceScopeToggled(source: BookSource, included: Boolean) {
        if (_uiState.value.privateOrigin) return
        val enabled = _uiState.value.enabledSources
        val current =
            if (_uiState.value.sourceScope.isEmpty()) enabled else _uiState.value.sourceScope
        val updated = if (included) (current + source).distinct() else current - source
        _uiState.update {
            it.copy(
                sourceScope = if (updated.toSet().containsAll(enabled)) emptyList() else updated,
            )
        }
        retry()
    }

    fun onSourceScopeReset() {
        if (_uiState.value.privateOrigin || _uiState.value.sourceScope.isEmpty()) return
        _uiState.update { it.copy(sourceScope = emptyList()) }
        retry()
    }

    /** Transient language facet (design 5.3). */
    fun onLanguageFacetChanged(mode: LanguageFacetMode, selected: List<String> = emptyList()) {
        _uiState.update { it.copy(languageMode = mode, languageSelected = selected) }
        retry()
    }

    /** Type tabs narrow results client-side; they never re-query or re-scope. */
    fun onFocusChanged(focus: DiscoveryFocus) {
        _uiState.update { it.copy(focus = focus) }
    }

    // --- Filter sheet facets (design 5.3) ---

    fun onDurationFacetChanged(facet: DurationFacet) {
        if (_uiState.value.durationFacet == facet) return
        _uiState.update { it.copy(durationFacet = facet) }
        retry()
    }

    fun onListeningFacetChanged(facet: ListeningFacet) {
        if (_uiState.value.listeningFacet == facet) return
        _uiState.update { it.copy(listeningFacet = facet) }
        retry()
    }

    /** HUMAN excludes synthetic and keeps unknown explicit; null keeps all. */
    fun onNarrationFacetChanged(narration: NarrationType?) {
        if (_uiState.value.narrationFacet == narration) return
        _uiState.update { it.copy(narrationFacet = narration) }
        retry()
    }

    fun onSortFacetChanged(sort: DiscoverySort) {
        if (_uiState.value.sortFacet == sort) return
        _uiState.update { it.copy(sortFacet = sort) }
        retry()
    }

    fun onClearFacets() {
        _uiState.update {
            it.copy(
                languageMode = LanguageFacetMode.PREFERRED,
                languageSelected = emptyList(),
                sourceScope = if (it.privateOrigin) it.sourceScope else emptyList(),
                activeGenres = emptySet(),
                activeCanonicalGenreIds = emptySet(),
                durationFacet = DurationFacet.ANY,
                listeningFacet = ListeningFacet.ANY,
                narrationFacet = null,
                sortFacet = DiscoverySort.RELEVANCE,
            )
        }
        retry()
    }

    // --- Recent queries (autocomplete v1: local, bounded, clearable) ---

    private fun recordRecentQuery(text: String) {
        if (_uiState.value.privateOrigin) return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        _uiState.update { s ->
            val updated = (listOf(trimmed) + s.recentQueries.filterNot { it == trimmed }).take(RECENT_LIMIT)
            s.copy(recentQueries = updated)
        }
    }

    fun onRecentQueryPicked(text: String) {
        onQueryChanged(text)
    }

    fun onClearRecentQueries() {
        _uiState.update { it.copy(recentQueries = emptyList()) }
    }

    /** IA type chips: re-run the active text query with the new preference. */
    fun onIaAudioTypeSelected(type: IaAudioType) {
        if (_uiState.value.iaAudioType == type) return
        _uiState.update { it.copy(iaAudioType = type) }
        // Chips re-query like any facet change; retry() covers every mode
        // (browse included), so a cancelled in-flight job is never left
        // spinning.
        retry()
    }

    /**
     * F7.8 (M36): the screen reports (last visible index, total item count)
     * together and the ViewModel decides. Load-more runs in the BOOKS focus
     * only - the ALL preview is bounded by its See all action and entity
     * focus shows the groups, so neither shows a load-more item nor
     * continues pages on its own.
     */
    fun onListViewportChanged(lastVisibleIndex: Int, totalItemsCount: Int) {
        val state = _uiState.value
        if (state.focus != DiscoveryFocus.BOOKS) return
        // A page-0 run owns the session until it lands: appending over an
        // in-flight load would cancel it (F7.10 review).
        if (state.status == SearchStatus.Loading) return
        // Review round 5, MAJOR 2: a failed append retries through the
        // footer's button only - the viewport must not loop on a failure.
        if (state.appendError != null) return
        if (!state.canLoadMore || state.isLoadingMore) return
        if (lastVisibleIndex < 0 || totalItemsCount <= 0) return
        if (emptyAppendRuns >= MAX_EMPTY_APPEND_RUNS) return
        // Trigger shortly before the end so the next page is ready on arrival.
        if (lastVisibleIndex >= totalItemsCount - LOAD_MORE_TRIGGER_DISTANCE) {
            loadMore()
        }
    }

    /**
     * Review round 5, MAJOR 1: retires the previous query's pagination offer
     * SYNCHRONOUSLY, before the new page-0 job is even launched. Every
     * page-0 entry point calls this first: baseQuery suspends on DataStore,
     * so the reset inside [runDiscovery] lands too late - a viewport
     * [loadMore] in that window would cancel the fresh page-0 job and
     * append the OLD landed query under the NEW facet.
     */
    private fun retirePagination() {
        // B3: bump the generation - the in-flight stream collection drops
        // every emission from before this bump (generation guard).
        discoveryGeneration++
        landedQuery = null
        sourceCursors = emptyMap()
        _uiState.update {
            // Review round 6, item 5: a page-0 path starting makes any append
            // footer disappear with the pagination offer it belonged to.
            it.copy(
                canLoadMore = false,
                publicLookupInProgress = false,
                isLoadingMore = false,
                loadMoreBlocked = false,
                appendError = null,
                pendingSources = emptyList(),
            )
        }
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.status == SearchStatus.Loading) return
        if (state.isLoadingMore || !state.canLoadMore) return
        if (emptyAppendRuns >= MAX_EMPTY_APPEND_RUNS) return
        // Review round 4, item 5: append the query whose results are on
        // screen - never the text a debounce is still holding.
        val landed = landedQuery ?: return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            val page = currentPage + 1
            // Review round 6, item 1: BOTH routes continue the landed query
            // EXACTLY - searchGenres rebuilds from live UI state, so a
            // settings language change would append page N+1 with different
            // languages and the old cursors.
            runDiscovery(landed, page = page, append = true)
        }
    }

    /**
     * Discovery mode selection (design 5.4). EXPANDED is consent-gated:
     * the one-time disclosure dialog on first use, and an explicit scope
     * confirmation when the current scope is personal-only. AVAILABLE always
     * returns with one action and keeps the query and facets.
     */
    fun onDiscoveryModeSelected(mode: DiscoveryMode) {
        if (mode == _uiState.value.discoveryMode) return
        if (mode == DiscoveryMode.AVAILABLE) {
            // One action back: metadata-only results are removed; the query,
            // facets and recording results are untouched. An in-flight
            // expansion belongs to the withdrawn mode: cancel it.
            expansionJob?.cancel()
            _uiState.update { it.copy(discoveryMode = mode, expandedWorks = emptyList(), expandedFailed = false) }
            return
        }
        // The expanded search belongs to the query on screen at tap time
        // (F7.10 review); the run is tracked so a new search cancels it.
        expandedText = _uiState.value.query.trim().takeIf { it.isNotEmpty() }
        expansionJob?.cancel()
        expansionJob = viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            if (!settings.expansionDisclosureAccepted) {
                // First expanded use: the one-time disclosure (per-query
                // consent stays per-query - this dialog informs, it does not
                // pre-authorise future expansions).
                _uiState.update { it.copy(showExpansionDisclosure = true) }
                return@launch
            }
            if (expansion.isPersonalOnlyScope()) {
                // Design 5.4: a personal-only query must not silently become
                // a public bibliographic search; confirm the scope expansion.
                _uiState.update { it.copy(showPrivateScopeConfirm = true) }
                return@launch
            }
            expansion.runExpansion(confirmedPrivateScope = false, expectedText = expandedText)
        }
    }

    /** Accepts the one-time disclosure and proceeds with the expansion. */
    fun onExpansionDisclosureAccept() {
        _uiState.update { it.copy(showExpansionDisclosure = false) }
        expansionJob?.cancel()
        expansionJob = viewModelScope.launch {
            settingsRepository.setExpansionDisclosureAccepted(true)
            if (expansion.isPersonalOnlyScope()) {
                _uiState.update { it.copy(showPrivateScopeConfirm = true) }
            } else {
                expansion.runExpansion(confirmedPrivateScope = false, expectedText = expandedText)
            }
        }
    }

    /** Dismisses the disclosure: the mode stays AVAILABLE (no expansion). */
    fun onExpansionDisclosureDismiss() {
        _uiState.update {
            it.copy(
                showExpansionDisclosure = false,
                discoveryMode = DiscoveryMode.AVAILABLE,
            )
        }
    }

    /** Confirms the personal-scope expansion: the query may leave externally. */
    fun onPrivateScopeConfirm() {
        _uiState.update { it.copy(showPrivateScopeConfirm = false) }
        expansionJob?.cancel()
        expansionJob = viewModelScope.launch {
            expansion.runExpansion(confirmedPrivateScope = true, expectedText = expandedText)
        }
    }

    fun onPrivateScopeDismiss() {
        _uiState.update {
            it.copy(
                showPrivateScopeConfirm = false,
                discoveryMode = DiscoveryMode.AVAILABLE,
            )
        }
    }

    fun retry() {
        retirePagination()
        val state = _uiState.value
        searchJob?.cancel()
        expansionJob?.cancel()
        searchJob = viewModelScope.launch {
            when {
                state.activeCanonicalGenreIds.isNotEmpty() ->
                    searchCanonicalGenres(state.activeCanonicalGenreIds.toList(), page = 0, append = false)
                state.activeGenres.isNotEmpty() ->
                    searchGenres(state.activeGenres.toList(), page = 0, append = false)
                state.query.isBlank() -> loadNewReleases()
                else -> search(state.query)
            }
        }
    }

    fun toggleBookmark(book: Book) {
        val key = SearchUiState.bookmarkKey(book)
        val bookmarked = key in _uiState.value.bookmarkedKeys
        viewModelScope.launch {
            bookRepository.setBookmarked(book, !bookmarked)
        }
    }

    /**
     * Searches each selected genre sequentially (polite to the API), merges and
     * dedupes. Per-genre results are cached individually in the repository.
     * [append] adds to the existing list (pagination); false replaces it.
     */
    private suspend fun searchGenres(genres: List<String>, page: Int, append: Boolean) {
        // Federated genre mode: the repository routes each genre only to the
        // sources whose own vocabulary carries it and reports the rest as
        // unsupported (design 5.3: never silently unfiltered).
        runDiscovery(
            session.baseQuery(_uiState.value, genres = genres),
            page = page,
            append = append,
        )
    }

    /** Federated canonical genre mode: IDs resolved per source by the repository. */
    private suspend fun searchCanonicalGenres(ids: List<String>, page: Int, append: Boolean) {
        runDiscovery(
            session.baseQuery(_uiState.value, text = "", canonicalGenreIds = ids),
            page = page,
            append = append,
        )
    }

    /**
     * Text search. [page] > 0 appends the next page (query-mode pagination;
     * the load-more path used to append feed pages to search results here).
     */
    private suspend fun search(query: String, page: Int = 0) {
        runDiscovery(session.baseQuery(_uiState.value, text = query), page = page, append = page > 0)
    }

    private suspend fun loadNewReleases() {
        runDiscovery(session.baseQuery(_uiState.value), page = 0, append = false)
    }

    /** Consecutive appends that added no visible rows (B11 auto-continue cap). */
    private var emptyAppendRuns = 0

    /**
     * The single federated path (unified catalogue design 7): one query
     * composes the enabled sources; the merge, outcomes and coverage notes
     * come back as one DiscoveryResults. Stale queries cancel through the
     * caller's job, so the newest query always wins.
     */
    private suspend fun runDiscovery(
        query: DiscoveryQuery,
        page: Int,
        append: Boolean,
        allowPagination: Boolean = true,
    ) {
        if (append) {
            _uiState.update { it.copy(isLoadingMore = true) }
        } else {
            emptyAppendRuns = 0
            currentPage = 0
            // F7.2: a fresh page-0 run opens a new cursor session.
            sourceCursors = emptyMap()
            _uiState.update {
                it.copy(
                    status = SearchStatus.Loading,
                    errorKind = null,
                    books = emptyList(),
                    entityResults = null,
                    outcomes = emptyList(),
                    scopeNote = null,
                    coverageNote = null,
                    localFacetCoverage = false,
                    resultsCached = false,
                    resultsFromCache = false,
                    partialSources = false,
                    appendError = null,
                    pageComplete = false,
                    expandedWorks = emptyList(),
                    expandedFailed = false,
                    // F7.10 review: a fresh page-0 run owns the session - the
                    // previous query's pagination offer must not survive it,
                    // or the viewport observer would append stale pages over
                    // the in-flight load.
                    canLoadMore = false,
                    isLoadingMore = false,
                    loadMoreBlocked = false,
                )
            }
        }
        if (isClosedPrivateQuery(_uiState.value, query)) {
            // A public-only scope sanitized to zero sources is CLOSED, never
            // the repository's empty-list convention for every public source.
            _uiState.update {
                it.copy(
                    status = SearchStatus.Success,
                    errorKind = null,
                    isLoadingMore = false,
                    pageComplete = true,
                    canLoadMore = false,
                    pendingSources = emptyList(),
                    appendError = null,
                    expandedLoading = false,
                )
            }
            return
        }
        if (_uiState.value.zeroSourcesEnabled) {
            _uiState.update { it.copy(status = SearchStatus.Success, isLoadingMore = false, pageComplete = true) }
            return
        }
        try {
            val booksBefore = if (append) _uiState.value.books else emptyList()
            // F7.2 (review round 3, major 5): the ViewModel owns the
            // per-source cursors - carried from the previous page and passed
            // back on this one; the repository keeps no session state.
            val queryWithCursors = query.copy(
                page = page,
                cursors = if (append) sourceCursors else emptyMap(),
            )
            // B3 (owner decision): page 0 and appends STREAM per source.
            // Generation guard: a new query, facet change or retirePagination
            // bumps the generation and cancels this job - a stale emission
            // landing anyway is dropped.
            val generation = discoveryGeneration
            val constraints = RecordingConstraints.from(query)
            session.searchStream(queryWithCursors).collect { results ->
                if (generation != discoveryGeneration) return@collect
                // B1 (review): the repository marks EXACTLY one emission
                // complete - intermediate snapshots are never final even when
                // their pendingSources happen to be empty.
                val final = results.complete
                // B3: an append's snapshots merge against the CURRENT list -
                // each snapshot carries a per-source slice, so the union
                // accumulates (and the two-identity dedupe collapses the
                // overlap).
                val currentBooks = if (append) _uiState.value.books else emptyList()
                _uiState.update { s ->
                    val merged = if (append) {
                        mergeAppendedPage(currentBooks, results.books, query.sort)
                    } else {
                        results.books // page 0 snapshots REPLACE the list
                    }
                    // Page-0 Error state: only on the FINAL emission. An
                    // append's all-failed goes to the append footer instead
                    // (appendError below), never to the page-level Error.
                    val allFailed = results.allFailed && !append && final
                    // Review round 5, MAJOR 2: an APPEND whose sources ALL
                    // failed keeps the list, names the failure in the footer,
                    // and offers a retry that continues with the cursors
                    // already kept - evaluated on the FINAL emission only.
                    val appendAllFailed = append && final && results.allFailed
                    val failureStatuses = results.outcomes
                        .filter {
                            it.status != org.readaloud.app.domain.model.SourceStatus.OK &&
                                it.status != org.readaloud.app.domain.model.SourceStatus.UNSUPPORTED
                        }
                        .map { it.status }
                        .toSet()
                    s.copy(
                        // Page 0: the FIRST emission already shows the books
                        // (B3 streaming); the Error state lands on the final
                        // emission only.
                        status = if (allFailed) SearchStatus.Error else SearchStatus.Success,
                        errorKind = if (allFailed) mapFailureKind(failureStatuses) else null,
                        appendError = if (appendAllFailed) mapFailureKind(failureStatuses) else null,
                        books = merged,
                        displayedRecordingConstraints = constraints,
                        outcomes = if (append) {
                            mergePageOutcomes(s.outcomes, results.outcomes)
                        } else {
                            results.outcomes
                        },
                        scopeNote = results.scopeNote,
                        coverageNote = results.coverageNote,
                        entityResults = when {
                            query.includeEntities && query.text.isNotBlank() && page == 0 && final ->
                                results.entityResults()
                            append -> s.entityResults
                            else -> null
                        },
                        localFacetCoverage = results.localFacetCoverage,
                        resultsCached = results.cached,
                        resultsFromCache = results.fromCache,
                        partialSources = results.partialPages,
                        // B3: the in-progress line - sources still running.
                        pendingSources = results.pendingSources,
                        // Review round 6: the page is complete only on the
                        // repository's one complete emission.
                        pageComplete = results.complete,
                        // Page 0: canLoadMore stays false until the final
                        // emission (a load-more before that would restart
                        // unfinished sources at page 0 and duplicate them).
                        // A failed append keeps pagination usable through the
                        // footer retry (round 5, MAJOR 2 + B3).
                        canLoadMore = when {
                            appendAllFailed -> true
                            final -> allowPagination && results.hasMore
                            else -> s.canLoadMore
                        },
                        isLoadingMore = if (final) false else append,
                    )
                }
                if (final && allowPagination) {
                    // Review round 4, item 3 + B3: cursors merge ONLY from the
                    // final emission; a fresh page-0 run resets the map.
                    sourceCursors = if (append) {
                        sourceCursors + results.continuations
                    } else {
                        results.continuations
                    }
                    // Review round 4, item 5: these results belong to this
                    // query - appends continue exactly it.
                    landedQuery = queryWithCursors
                    currentPage = page
                }
                if (append && final) {
                    val added = _uiState.value.books.size - booksBefore.size
                    emptyAppendRuns = if (added == 0) emptyAppendRuns + 1 else 0
                    when {
                        // B11 cap: the auto-continue never runs over a failed
                        // append (the footer owns that retry).
                        results.allFailed -> Unit
                        emptyAppendRuns >= MAX_EMPTY_APPEND_RUNS ->
                            _uiState.update { it.copy(loadMoreBlocked = true) }

                        added == 0 && _uiState.value.canLoadMore ->
                            continueQuery(query)
                    }
                }
                // An already-expanded query refreshes its metadata-only
                // section with the fresh results; expansion itself is never
                // automatic, and only for the text it was expanded with
                // (F7.10 review). F7 re-check: the refresh goes through
                // [expansionJob] - cancel, then reassign - so an Expand
                // tapped while this page-0 load was in flight cannot race
                // the refresh; at most one expansion runs.
                if (!append &&
                    final &&
                    _uiState.value.discoveryMode == DiscoveryMode.EXPANDED &&
                    query.text.trim() == expandedText
                ) {
                    // Capture before launch: the coroutine must not read a
                    // `expandedText` that a later tap may already have
                    // replaced - this refresh belongs to THIS query's text.
                    val expectedText = expandedText
                    expansionJob?.cancel()
                    expansionJob = viewModelScope.launch {
                        expansion.runExpansion(
                            confirmedPrivateScope = false,
                            expectedText = expectedText,
                        )
                    }
                }
            }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            if (e is kotlinx.coroutines.TimeoutCancellationException) {
                // A timeout is a failure, not the caller's cancellation.
                _uiState.update {
                    it.copy(
                        status = SearchStatus.Error,
                        errorKind = errorKindOf(e),
                        isLoadingMore = false,
                        pendingSources = emptyList(),
                    )
                }
                return
            }
            // Cancellation must not leave lane flags stuck - a cancelled
            // search never writes Error (F7.0/F7.11 rows).
            _uiState.update { it.copy(isLoadingMore = false, expandedLoading = false) }
            throw e
        } catch (t: Throwable) {
            // Review B5: the broad catch is back - a Room SQLiteException in
            // applyLocalFacets (or any infra failure) must not crash the app.
            // pendingSources clears so the "Still searching" line cannot stick.
            _uiState.update {
                it.copy(
                    status = SearchStatus.Error,
                    errorKind = errorKindOf(t),
                    isLoadingMore = false,
                    pendingSources = emptyList(),
                )
            }
        }
    }

    /**
     * Continues the appended [query] by one page WITHOUT cancelling the
     * running job (F7.10 review): the auto-continue fires from inside the
     * append's own success path, where `searchJob` still refers to this very
     * coroutine. The new assignment replaces the finished job's reference.
     */
    private fun continueQuery(query: DiscoveryQuery) {
        val page = currentPage + 1
        // Review round 5, MAJOR 1 + review round 6, item 1: the auto-continue
        // runs the LANDED query EXACTLY (its languages, focus, facets) - a
        // live-state rebuild would append with changed settings.
        val landed = landedQuery ?: query
        searchJob = viewModelScope.launch {
            runDiscovery(landed, page = page, append = true)
        }
    }

    /** Manual "Load more": resets the empty-append cap and loads the next page. */
    fun onManualLoadMore() {
        emptyAppendRuns = 0
        _uiState.update { it.copy(loadMoreBlocked = false) }
        loadMore()
    }

    /**
     * Review round 5, MAJOR 2: the failed append's footer retry - clears the
     * error and continues with the cursors already kept (the failed page
     * contributed no continuations, so the map IS the kept state).
     */
    fun onAppendRetry() {
        _uiState.update { it.copy(appendError = null) }
        loadMore()
    }

    private fun errorKindOf(e: Throwable): SearchErrorKind = when {
        e is org.readaloud.app.data.remote.RateLimitException -> SearchErrorKind.RATE_LIMITED
        e is IOException -> SearchErrorKind.NETWORK
        else -> SearchErrorKind.GENERIC
    }

    /**
     * Review round 4, item 6 + review round 5, minor 1: a page whose sources
     * all failed maps by the failure KIND - offline reads as the network
     * error, rate limiting names itself. An all-UNSUPPORTED page (or any
     * page without real failures) stays GENERIC.
     */
    private fun mapFailureKind(
        failureStatuses: Set<org.readaloud.app.domain.model.SourceStatus>,
    ): SearchErrorKind = when {
        failureStatuses.isEmpty() -> SearchErrorKind.GENERIC
        failureStatuses == setOf(org.readaloud.app.domain.model.SourceStatus.RATE_LIMITED) ->
            SearchErrorKind.RATE_LIMITED
        failureStatuses.all { it == org.readaloud.app.domain.model.SourceStatus.OFFLINE } ->
            SearchErrorKind.NETWORK
        else -> SearchErrorKind.GENERIC
    }

    private companion object {
        const val DEBOUNCE_MS = 300L
        const val RECENT_LIMIT = 8

        /** The observer triggers this many rows before the end of the list. */
        const val LOAD_MORE_TRIGGER_DISTANCE = 4

        /** B11: automatic continuation stops after this many row-less appends. */
        const val MAX_EMPTY_APPEND_RUNS = 3
    }
}
