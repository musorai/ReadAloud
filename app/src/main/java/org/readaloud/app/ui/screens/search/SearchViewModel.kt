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
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.DiscoveryFocus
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

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val settingsRepository: SettingsRepository,
    private val savedSearchRepository: SavedSearchRepository,
    private val entitySearchRepository: EntitySearchRepository,
    private val discoveryRepository: DiscoveryRepository,
    private val expandedDiscoveryRepository: ExpandedDiscoveryRepository,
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

    private var searchJob: Job? = null
    private var currentPage = 0

    private var sourceInitialized = false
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
                if (first) {
                    lastDiscoverySig = sig
                    if (enabled.isNotEmpty()) loadNewReleases()
                } else if (sig != lastDiscoverySig) {
                    // Discovery scope or server configuration changed (design
                    // 4.1/4.2): the federated result follows, so the current
                    // mode re-runs.
                    lastDiscoverySig = sig
                    retry()
                }
                viewModelScope.launch {
                    _uiState.update { it.copy(genreOptions = session.genreOptions(enabled)) }
                }
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(browseSort = settings.browseSort) }
            }
        }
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

    /** Closes the field and returns to the unfiltered browse list. */
    fun closeSearch() {
        searchJob?.cancel()
        // Closing keeps the active query as a recent (autocomplete v1).
        recordRecentQuery(_uiState.value.query)
        _uiState.update {
            it.copy(searchVisible = false, query = "", activeGenres = emptySet(), entityResults = null)
        }
        searchJob = viewModelScope.launch { loadNewReleases() }
    }

    fun onBrowseSortSelected(sort: BrowseSort) {
        if (_uiState.value.browseSort == sort) return
        viewModelScope.launch { settingsRepository.setBrowseSort(sort) }
    }

    fun onQueryChanged(text: String) {
        // Text search wins over genre selection
        _uiState.update { it.copy(query = text, activeGenres = emptySet(), errorKind = null) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            if (text.isBlank()) {
                loadNewReleases()
            } else {
                search(text.trim())
            }
        }
    }

    fun onSearchSubmitted() {
        searchJob?.cancel()
        val query = _uiState.value.query.trim()
        recordRecentQuery(query)
        viewModelScope.launch {
            if (query.isBlank()) {
                loadNewReleases()
            } else {
                search(query)
            }
        }
    }

    /** Toggles a genre in the multi-select set; empty set returns to browse mode. */
    /**
     * Applies a source and selects one of its genres (Explore Genres lane on
     * Home hands off here). The selection re-runs the genre search on that
     * source; nothing is silently broadened if the source cannot filter.
     */
    fun prefillGenre(genre: String) {
        // Federated genre search spans the enabled sources; the repository
        // routes the genre only to sources whose vocabulary carries it.
        onGenreToggled(genre)
    }

    fun onGenreToggled(genre: String) {
        searchJob?.cancel()
        val current = _uiState.value.activeGenres
        val updated = if (genre in current) current - genre else current + genre
        _uiState.update { it.copy(activeGenres = updated, query = "", errorKind = null) }
        searchJob = viewModelScope.launch {
            if (updated.isEmpty()) {
                loadNewReleases()
            } else {
                searchGenres(updated.toList(), page = 0, append = false)
            }
        }
    }

    /**
     * Phase 12: save the active query (text, source, genres, sort) as a saved
     * search. The saved search stores the query, never a frozen result list.
     */
    fun saveCurrentSearch(name: String) {
        val state = _uiState.value
        if (state.query.isBlank()) return
        viewModelScope.launch {
            savedSearchRepository.save(
                name = name,
                query = SavedSearchMapper.toQuery(state),
            )
        }
    }

    /**
     * Rerun a saved query (design 8): the saved search restores its effective
     * semantics - text, scope, genres, language, facets and sort. An explicit
     * saved scope stays scoped; the repository intersects it with enablement
     * and explains a disabled scope instead of broadening.
     */
    fun onRerunSavedQuery(query: SavedSearchQuery) {
        sourceInitialized = true
        _uiState.update(SavedSearchMapper.stateUpdate(query))
        searchJob?.cancel()
        if (query.genres.isNotEmpty()) {
            // Genre mode: restore the saved selection and search it.
            _uiState.update { it.copy(query = "", activeGenres = query.genres.toSet()) }
            searchJob = viewModelScope.launch {
                searchGenres(query.genres.toList(), page = 0, append = false)
            }
        } else if (query.text.isNotBlank()) {
            onQueryChanged(query.text)
        } else {
            onSearchSubmitted()
        }
    }

    /**
     * Transient source scope (design 5.3): replaces the retired default-source
     * choice. An explicit scope intersects with enablement in the repository;
     * reset returns to all enabled sources.
     */
    fun onSourceSelected(source: BookSource) {
        sourceInitialized = true
        _uiState.update { it.copy(sourceScope = listOf(source), activeGenres = emptySet()) }
        retry()
    }

    /** Filter-sheet source facet: include/exclude one enabled source. */
    fun onSourceScopeToggled(source: BookSource, included: Boolean) {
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
        if (_uiState.value.sourceScope.isEmpty()) return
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
                sourceScope = emptyList(),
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
        searchJob?.cancel()
        _uiState.update { it.copy(iaAudioType = type) }
        val state = _uiState.value
        if (state.query.isNotBlank() && state.activeGenres.isEmpty()) {
            searchJob = viewModelScope.launch { search(state.query) }
        }
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.isLoadingMore || !state.canLoadMore) return
        searchJob?.cancel()
        val genres = state.activeGenres
        searchJob = viewModelScope.launch {
            val page = currentPage + 1
            if (genres.isNotEmpty()) {
                searchGenres(genres.toList(), page = page, append = true)
            } else {
                // Query mode paginates the search; idle browse paginates the
                // merged feed. Both go through the same federated path.
                search(state.query, page = page)
            }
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
            // facets and recording results are untouched.
            _uiState.update { it.copy(discoveryMode = mode, expandedWorks = emptyList(), expandedFailed = false) }
            return
        }
        viewModelScope.launch {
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
            expansion.runExpansion(confirmedPrivateScope = false)
        }
    }

    /** Accepts the one-time disclosure and proceeds with the expansion. */
    fun onExpansionDisclosureAccept() {
        _uiState.update { it.copy(showExpansionDisclosure = false) }
        viewModelScope.launch {
            settingsRepository.setExpansionDisclosureAccepted(true)
            if (expansion.isPersonalOnlyScope()) {
                _uiState.update { it.copy(showPrivateScopeConfirm = true) }
            } else {
                expansion.runExpansion(confirmedPrivateScope = false)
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
        viewModelScope.launch { expansion.runExpansion(confirmedPrivateScope = true) }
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
        val state = _uiState.value
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            when {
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

    /**
     * Text search. [page] > 0 appends the next page (query-mode pagination;
     * the load-more path used to append feed pages to search results here).
     */
    private suspend fun search(query: String, page: Int = 0) {
        runDiscovery(session.baseQuery(_uiState.value, text = query), page = page, append = page > 0)
    }

    private suspend fun loadNewReleases() {
        if (_uiState.value.zeroSourcesEnabled) return // notice instead of a query
        runDiscovery(session.baseQuery(_uiState.value), page = 0, append = false)
    }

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
    ) {
        if (append) {
            _uiState.update { it.copy(isLoadingMore = true) }
        } else {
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
                    expandedWorks = emptyList(),
                    expandedFailed = false,
                )
            }
        }
        session.execute(query, page)
            .onSuccess { results ->
                _uiState.update { s ->
                    val merged = if (append) {
                        (s.books + results.books).distinctBy { b -> SearchUiState.bookmarkKey(b) }
                    } else {
                        results.books
                    }
                    val allFailed = results.allFailed && !append
                    s.copy(
                        status = if (allFailed) SearchStatus.Error else SearchStatus.Success,
                        errorKind = if (allFailed) SearchErrorKind.GENERIC else null,
                        books = merged,
                        // Append pages merge outcomes: a source whose books are
                        // already on screen is never reported unavailable by a
                        // later page's failure (mergePageOutcomes).
                        outcomes = if (append) {
                            mergePageOutcomes(s.outcomes, results.outcomes)
                        } else {
                            results.outcomes
                        },
                        scopeNote = results.scopeNote,
                        coverageNote = results.coverageNote,
                        entityResults = if (query.text.isNotBlank()) results.entityResults() else null,
                        localFacetCoverage = results.localFacetCoverage,
                        resultsCached = results.cached,
                        canLoadMore = results.hasMore,
                        isLoadingMore = false,
                    )
                }
                currentPage = page
                // An already-expanded query refreshes its metadata-only section
                // with the fresh results; expansion itself is never automatic.
                if (!append && _uiState.value.discoveryMode == DiscoveryMode.EXPANDED) {
                    expansion.runExpansion(confirmedPrivateScope = false)
                }
            }.onFailure { e ->
                _uiState.update {
                    it.copy(
                        status = SearchStatus.Error,
                        errorKind = errorKindOf(e),
                        isLoadingMore = false,
                    )
                }
            }
    }

    private fun errorKindOf(e: Throwable): SearchErrorKind = when {
        e is IOException -> SearchErrorKind.NETWORK
        else -> SearchErrorKind.GENERIC
    }

    private companion object {
        const val DEBOUNCE_MS = 300L
        const val RECENT_LIMIT = 8
    }
}
