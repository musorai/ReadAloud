package org.readaloud.app.ui.screens.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.repository.BookRepository
import javax.inject.Inject

enum class SearchStatus { Idle, Loading, Success, Error }

/**
 * Transient language facet for discovery (design 5.3): PREFERRED applies the
 * stored listening languages, ALL overrides filtering, SELECTED narrows to an
 * explicit set. A preference, not a query filter, stays in settings; this is
 * the per-session choice.
 */
enum class LanguageFacetMode { PREFERRED, ALL, SELECTED }

/** Error kinds mapped to localized strings in the UI (ViewModels stay context-free). */
enum class SearchErrorKind { NETWORK, RATE_LIMITED, GENERIC }

/**
 * Browse-mode ordering. [queryBlank] false means a text query is active and the
 * server's relevance order must stay untouched. Pure so unit tests can exercise it.
 */
internal fun sortedBrowse(
    books: List<Book>,
    sort: BrowseSort,
    queryBlank: Boolean,
): List<Book> = when (sort) {
    BrowseSort.NEWEST -> books
    BrowseSort.TITLE ->
        if (queryBlank) books.sortedBy { it.title.lowercase() } else books
    BrowseSort.AUTHOR ->
        if (queryBlank) books.sortedBy { it.author.lowercase() } else books
}

data class SearchUiState(
    val source: BookSource = BookSource.LIBRIVOX,
    val query: String = "",
    /** Selected genres (multi-select). Empty = text search / browse mode. */
    val activeGenres: Set<String> = emptySet(),
    val status: SearchStatus = SearchStatus.Idle,
    val books: List<Book> = emptyList(),
    val errorKind: SearchErrorKind? = null,
    val canLoadMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val bookmarkedKeys: Set<String> = emptySet(),
    /** Search field lives in the top bar (morph pattern); false = hidden. */
    val searchVisible: Boolean = false,
    val browseSort: BrowseSort = BrowseSort.NEWEST,
    /** A server URL is configured; the dropdown offers the server source only then. */
    val serverConfigured: Boolean = false,
    /** Sources enabled for discovery (settings); the dropdown offers these only. */
    val enabledSources: List<BookSource> = BookSource.entries.toList(),
    /** No source enabled: the screen shows a manage-sources notice, not a spinner. */
    val zeroSourcesEnabled: Boolean = false,
    /**
     * Internet Archive audio-type preference (owner decision 2026-12-06).
     * AUDIOBOOKS ranks tagged audiobooks first and appends untagged audio;
     * PODCASTS filters to IA's podcast subject marker. Query-mode only.
     */
    val iaAudioType: org.readaloud.app.domain.model.IaAudioType =
        org.readaloud.app.domain.model.IaAudioType.ALL,
    /**
     * Entity-grouped results for the active text query (Phase 12), null when the
     * source has no entity search or the query is not a text search. Failures are
     * carried per source; a failing source never blanks the others.
     */
    val entityResults: org.readaloud.app.domain.model.EntitySearchResults? = null,
    /** Per-source outcomes of the last federated query (coverage banner). */
    val outcomes: List<org.readaloud.app.domain.model.SourceOutcome> = emptyList(),
    /** The query was scoped to disabled or unconfigured sources (design 7.1). */
    val scopeNote: String? = null,
    /** A facet cannot be enforced everywhere (design 5.3 coverage note). */
    val coverageNote: String? = null,
    /** Transient source facet; empty = all enabled sources. */
    val sourceScope: List<BookSource> = emptyList(),
    /** Transient language facet (design 5.3); PREFERRED is the default. */
    val languageMode: LanguageFacetMode = LanguageFacetMode.PREFERRED,
    val languageSelected: List<String> = emptyList(),
    /** Result grouping; type tabs narrow results, not providers. */
    val focus: org.readaloud.app.domain.model.DiscoveryFocus =
        org.readaloud.app.domain.model.DiscoveryFocus.ALL,
    /** Browse vocabulary union across the enabled sources (genre chips). */
    val genreOptions: List<Pair<String, String>> = emptyList(),
    /** Local facets filtered the merged page (design 5.3 coverage honesty). */
    val localFacetCoverage: Boolean = false,
    /** Results served from cache while offline; never labelled confirmed live. */
    val resultsCached: Boolean = false,
    /** F5 review fix 2: cache HITS while online (noted, not "offline"). */
    val resultsFromCache: Boolean = false,
    /** F5 review fix 8: at least one source's page reported itself partial. */
    val partialSources: Boolean = false,
    /** Filter-sheet facets (design 5.3); defaults mean "no filter". */
    val durationFacet: org.readaloud.app.domain.model.DurationFacet =
        org.readaloud.app.domain.model.DurationFacet.ANY,
    val listeningFacet: org.readaloud.app.domain.model.ListeningFacet =
        org.readaloud.app.domain.model.ListeningFacet.ANY,
    /** HUMAN excludes synthetic and keeps unknown; null keeps everything. */
    val narrationFacet: NarrationType? = null,
    val sortFacet: org.readaloud.app.domain.model.DiscoverySort =
        org.readaloud.app.domain.model.DiscoverySort.RELEVANCE,
    /** Recent queries: local, bounded, clearable (design 5.2 autocomplete v1). */
    val recentQueries: List<String> = emptyList(),
    /**
     * Discovery mode (design 5.4): AVAILABLE (default, availability-first) or
     * EXPANDED (explicit user action only - never automatic, including on
     * source failure). Switching back removes the metadata-only results.
     */
    val discoveryMode: org.readaloud.app.domain.model.DiscoveryMode =
        org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE,
    /** Metadata-only works for the expanded query, in a distinct section. */
    val expandedWorks: List<org.readaloud.app.domain.model.MetadataWork> = emptyList(),
    val expandedLoading: Boolean = false,
    /** The external metadata service failed; recording results are retained. */
    val expandedFailed: Boolean = false,
    /** One-time disclosure dialog on first expanded use (per-query consent). */
    val showExpansionDisclosure: Boolean = false,
    /** Personal-only scope: confirm before the query leaves for a public service. */
    val showPrivateScopeConfirm: Boolean = false,
) {
    /** Count of non-default facets for the Filters chip summary. */
    fun activeFacetCount(): Int {
        var n = 0
        if (languageMode != LanguageFacetMode.PREFERRED) n++
        if (sourceScope.isNotEmpty()) n++
        if (activeGenres.isNotEmpty()) n++
        if (durationFacet != org.readaloud.app.domain.model.DurationFacet.ANY) n++
        if (listeningFacet != org.readaloud.app.domain.model.ListeningFacet.ANY) n++
        if (narrationFacet != null) n++
        if (sortFacet != org.readaloud.app.domain.model.DiscoverySort.RELEVANCE) n++
        return n
    }
    fun isBookmarked(book: Book) = bookmarkKey(book) in bookmarkedKeys

    /**
     * Display order for the list. Browse mode (blank query) applies [browseSort]
     * over the books loaded so far; new pages merge in and re-sort. Text queries
     * keep relevance order untouched.
     */
    /**
     * Display order. Federated browse merges per-source feeds; the persisted
     * browse sort applies to the merged list (text queries keep merge order).
     */
    fun displayBooks(): List<Book> =
        if (sortFacet == org.readaloud.app.domain.model.DiscoverySort.RELEVANCE) {
            sortedBrowse(books, browseSort, query.isBlank())
        } else {
            books
        }

    companion object {
        const val PAGE_SIZE = 20
        fun bookmarkKey(book: Book) = "${book.source.name}:${book.id}"
    }
}

/**
 * Verified-working genre names only - the LibriVox API 500s on unknown genres
 * (Mystery, Adventure, Children, Thriller, Fantasy, Horror, Classic, Travel,
 * Crime, Essay, Short Story, Play, Novel all confirmed 500 on 2026-12-05).
 * This list is the verified set from live probes; re-probe before extending.
 */
/** Alias kept for callers; the canonical list lives in the domain. */
val VERIFIED_GENRES: List<String>
    get() = org.readaloud.app.domain.model.CatalogGenres.LIBRIVOX_VERIFIED

/**
 * akniga.org sections (slug -> display label). Labels are the site's own Russian
 * names - shown in the original language, not translated. Scraped from
 * https://akniga.org/sections/ on 2026-12-05; section pages use the same card
 * structure as search with pagination at /section/{slug}/pageN/.
 */
val AKNINGA_SECTIONS: List<Pair<String, String>> =
    org.readaloud.app.domain.model.CatalogGenres.AKNINGA_SECTIONS

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
    private val savedSearchRepository: org.readaloud.app.domain.repository.SavedSearchRepository,
    private val entitySearchRepository: org.readaloud.app.domain.repository.EntitySearchRepository,
    private val discoveryRepository: org.readaloud.app.domain.repository.DiscoveryRepository,
    private val expandedDiscoveryRepository:
        org.readaloud.app.domain.repository.ExpandedDiscoveryRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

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
                val enabled = org.readaloud.app.domain.model.DiscoveryScope.enabledSources(settings)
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
                refreshGenreOptions(enabled)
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
                query = org.readaloud.app.domain.model.SavedSearchQuery(
                    text = state.query.trim(),
                    entityType = org.readaloud.app.domain.model.EntityType.BOOKS,
                    // A single-source transient scope persists as an explicit
                    // scope; "all enabled" persists as null and resolves at
                    // run time (design 8).
                    source = state.sourceScope.singleOrNull(),
                    genres = state.activeGenres.toList(),
                    sort = state.browseSort,
                    // The saved search stores the effective query semantics
                    // (design 8): mode, facets, language and sort.
                    discoveryMode = state.discoveryMode,
                    durationFacet = state.durationFacet,
                    listeningFacet = state.listeningFacet,
                    languages = if (state.languageMode == LanguageFacetMode.SELECTED) {
                        state.languageSelected
                    } else {
                        emptyList()
                    },
                    languagesAll = state.languageMode == LanguageFacetMode.ALL,
                    discoverySort = if (state.sortFacet ==
                        org.readaloud.app.domain.model.DiscoverySort.RELEVANCE
                    ) {
                        null
                    } else {
                        state.sortFacet.name
                    },
                ),
            )
        }
    }

    /**
     * Rerun a saved query (design 8): the saved search restores its effective
     * semantics - text, scope, genres, language, facets and sort. An explicit
     * saved scope stays scoped; the repository intersects it with enablement
     * and explains a disabled scope instead of broadening.
     */
    fun onRerunSavedQuery(query: org.readaloud.app.domain.model.SavedSearchQuery) {
        sourceInitialized = true
        val languages = query.languages.ifEmpty {
            query.language?.let { listOf(it) } ?: emptyList()
        }
        _uiState.update {
            it.copy(
                searchVisible = true,
                sourceScope = query.source?.let { s -> listOf(s) } ?: emptyList(),
                // Design 8: the saved search restores its discovery mode.
                // Legacy saves decode to AVAILABLE; an expanded save reruns
                // expanded (the repository still gates a personal-only scope
                // behind an explicit confirmation).
                discoveryMode = query.discoveryMode,
                expandedWorks = emptyList(),
                expandedFailed = false,
                durationFacet = query.durationFacet,
                listeningFacet = query.listeningFacet,
                narrationFacet = query.narrationType,
                sortFacet = query.discoverySort?.let {
                    org.readaloud.app.domain.model.DiscoverySort.fromStored(it)
                } ?: org.readaloud.app.domain.model.DiscoverySort.RELEVANCE,
                languageMode = when {
                    query.languagesAll -> LanguageFacetMode.ALL
                    languages.isNotEmpty() -> LanguageFacetMode.SELECTED
                    else -> LanguageFacetMode.PREFERRED
                },
                languageSelected = languages,
            )
        }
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
    fun onFocusChanged(focus: org.readaloud.app.domain.model.DiscoveryFocus) {
        _uiState.update { it.copy(focus = focus) }
    }

    // --- Filter sheet facets (design 5.3) ---

    fun onDurationFacetChanged(facet: org.readaloud.app.domain.model.DurationFacet) {
        if (_uiState.value.durationFacet == facet) return
        _uiState.update { it.copy(durationFacet = facet) }
        retry()
    }

    fun onListeningFacetChanged(facet: org.readaloud.app.domain.model.ListeningFacet) {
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

    fun onSortFacetChanged(sort: org.readaloud.app.domain.model.DiscoverySort) {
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
                durationFacet = org.readaloud.app.domain.model.DurationFacet.ANY,
                listeningFacet = org.readaloud.app.domain.model.ListeningFacet.ANY,
                narrationFacet = null,
                sortFacet = org.readaloud.app.domain.model.DiscoverySort.RELEVANCE,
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
    fun onIaAudioTypeSelected(type: org.readaloud.app.domain.model.IaAudioType) {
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
    fun onDiscoveryModeSelected(mode: org.readaloud.app.domain.model.DiscoveryMode) {
        if (mode == _uiState.value.discoveryMode) return
        if (mode == org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE) {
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
            if (isPersonalOnlyScope()) {
                // Design 5.4: a personal-only query must not silently become
                // a public bibliographic search; confirm the scope expansion.
                _uiState.update { it.copy(showPrivateScopeConfirm = true) }
                return@launch
            }
            runExpansion(confirmedPrivateScope = false)
        }
    }

    /** Accepts the one-time disclosure and proceeds with the expansion. */
    fun onExpansionDisclosureAccept() {
        _uiState.update { it.copy(showExpansionDisclosure = false) }
        viewModelScope.launch {
            settingsRepository.setExpansionDisclosureAccepted(true)
            if (isPersonalOnlyScope()) {
                _uiState.update { it.copy(showPrivateScopeConfirm = true) }
            } else {
                runExpansion(confirmedPrivateScope = false)
            }
        }
    }

    /** Dismisses the disclosure: the mode stays AVAILABLE (no expansion). */
    fun onExpansionDisclosureDismiss() {
        _uiState.update {
            it.copy(
                showExpansionDisclosure = false,
                discoveryMode = org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE,
            )
        }
    }

    /** Confirms the personal-scope expansion: the query may leave externally. */
    fun onPrivateScopeConfirm() {
        _uiState.update { it.copy(showPrivateScopeConfirm = false) }
        viewModelScope.launch { runExpansion(confirmedPrivateScope = true) }
    }

    fun onPrivateScopeDismiss() {
        _uiState.update {
            it.copy(
                showPrivateScopeConfirm = false,
                discoveryMode = org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE,
            )
        }
    }

    /** True when the effective scope contains only the personal server. */
    private suspend fun isPersonalOnlyScope(): Boolean {
        val s = _uiState.value
        val enabled = org.readaloud.app.domain.model.DiscoveryScope
            .enabledSources(settingsRepository.settings.first())
        val scope = if (s.sourceScope.isEmpty()) enabled else enabled.filter { it in s.sourceScope }
        return scope.isNotEmpty() && scope.all { it == BookSource.ABS_SERVER }
    }

    /**
     * Runs the expanded query against the external metadata service with the
     * current recording results: verified title matches belong with their
     * recordings, and the outcome decides "none in your sources" versus
     * "check incomplete". A failure never blanks the recording results.
     */
    private suspend fun runExpansion(confirmedPrivateScope: Boolean) {
        val s = _uiState.value
        if (s.query.isBlank()) return
        _uiState.update { it.copy(discoveryMode = org.readaloud.app.domain.model.DiscoveryMode.EXPANDED, expandedLoading = true) }
        val available = org.readaloud.app.domain.model.DiscoveryResults(
            books = s.books,
            outcomes = s.outcomes,
        )
        val query = baseQuery(text = s.query)
        val result = runCatching {
            expandedDiscoveryRepository.expand(query, available, confirmedPrivateScope)
        }.getOrNull()
        if (result == null) {
            // External failure: recording results stay; partial-coverage note.
            _uiState.update {
                it.copy(expandedLoading = false, expandedFailed = true)
            }
            return
        }
        if (result.scopeBlocked) {
            // The repository refuses a personal-only scope without explicit
            // expansion: confirm first (never silently external).
            _uiState.update {
                it.copy(expandedLoading = false, showPrivateScopeConfirm = true)
            }
            return
        }
        _uiState.update {
            it.copy(
                expandedLoading = false,
                expandedFailed = result.failed,
                expandedWorks = result.works,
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
            baseQuery(genres = genres),
            page = page,
            append = append,
        )
    }

    /**
     * Text search. [page] > 0 appends the next page (query-mode pagination;
     * the load-more path used to append feed pages to search results here).
     */
    private suspend fun search(query: String, page: Int = 0) {
        runDiscovery(baseQuery(text = query), page = page, append = page > 0)
    }

    private suspend fun loadNewReleases() {
        if (_uiState.value.zeroSourcesEnabled) return // notice instead of a query
        runDiscovery(baseQuery(), page = 0, append = false)
    }

    /**
     * The single federated path (unified catalogue design 7): one query
     * composes the enabled sources; the merge, outcomes and coverage notes
     * come back as one DiscoveryResults. Stale queries cancel through the
     * caller's job, so the newest query always wins.
     */
    private suspend fun runDiscovery(
        query: org.readaloud.app.domain.model.DiscoveryQuery,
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
                    resultsFromCache = false,
                    partialSources = false,
                    expandedWorks = emptyList(),
                    expandedFailed = false,
                )
            }
        }
        runCatching {
            discoveryRepository.search(query.copy(page = page))
        }.onSuccess { results ->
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
                        org.readaloud.app.domain.model.mergePageOutcomes(s.outcomes, results.outcomes)
                    } else {
                        results.outcomes
                    },
                    scopeNote = results.scopeNote,
                    coverageNote = results.coverageNote,
                    entityResults = if (query.text.isNotBlank()) results.entityResults() else null,
                    localFacetCoverage = results.localFacetCoverage,
                    resultsCached = results.cached,
                    resultsFromCache = results.fromCache,
                    partialSources = results.partialPages,
                    canLoadMore = results.hasMore,
                    isLoadingMore = false,
                )
            }
            currentPage = page
            // An already-expanded query refreshes its metadata-only section
            // with the fresh results; expansion itself is never automatic.
            if (!append && _uiState.value.discoveryMode ==
                org.readaloud.app.domain.model.DiscoveryMode.EXPANDED
            ) {
                runExpansion(confirmedPrivateScope = false)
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

    /** Builds the common query intent from the current session state. */
    private suspend fun baseQuery(
        text: String = "",
        genres: List<String> = emptyList(),
    ): org.readaloud.app.domain.model.DiscoveryQuery {
        val s = _uiState.value
        val settings = settingsRepository.settings.first()
        val languages = when (s.languageMode) {
            LanguageFacetMode.PREFERRED -> settings.preferredLanguages
            LanguageFacetMode.ALL -> emptyList()
            LanguageFacetMode.SELECTED -> s.languageSelected
        }
        return org.readaloud.app.domain.model.DiscoveryQuery(
            text = text,
            focus = if (text.isBlank() && genres.isEmpty()) {
                org.readaloud.app.domain.model.DiscoveryFocus.ALL
            } else {
                s.focus
            },
            sources = s.sourceScope,
            languages = languages,
            languagesAll = s.languageMode == LanguageFacetMode.ALL,
            genres = genres,
            narration = s.narrationFacet,
            duration = s.durationFacet,
            listening = s.listeningFacet,
            sort = s.sortFacet,
            pageSize = SearchUiState.PAGE_SIZE,
            iaAudioType = s.iaAudioType,
        )
    }

    /**
     * Browse vocabulary union across the enabled sources (genre chips): each
     * chip is a real filter for at least one source, so nothing is offered
     * that no catalogue can honour (design 5.1).
     */
    private fun refreshGenreOptions(sources: List<BookSource>) {
        viewModelScope.launch {
            val options = mutableListOf<Pair<String, String>>()
            if (BookSource.LIBRIVOX in sources) {
                options += org.readaloud.app.domain.model.CatalogGenres.LIBRIVOX_VERIFIED
                    .map { it to it }
            }
            if (BookSource.AKNINGA in sources) {
                options += org.readaloud.app.domain.model.CatalogGenres.AKNINGA_SECTIONS
            }
            if (BookSource.KNIGAVUHE in sources) {
                // Static vocabulary (finding 13): slug tokens, site labels.
                options += org.readaloud.app.domain.model.CatalogGenres.KNIGAVUHE_GENRES
            }
            if (BookSource.ABS_SERVER in sources) {
                options += runCatching {
                    entitySearchRepository.genreSuggestions(BookSource.ABS_SERVER)
                }.getOrDefault(emptyList()).map { it to it }
            }
            _uiState.update {
                it.copy(genreOptions = options.distinctBy { pair -> pair.first.lowercase() })
            }
        }
    }

    private fun errorKindOf(e: Throwable): SearchErrorKind = when {
        e is org.readaloud.app.data.remote.RateLimitException -> SearchErrorKind.RATE_LIMITED
        e is java.io.IOException -> SearchErrorKind.NETWORK
        else -> SearchErrorKind.GENERIC
    }

    private companion object {
        const val DEBOUNCE_MS = 300L
        const val RECENT_LIMIT = 8
    }
}