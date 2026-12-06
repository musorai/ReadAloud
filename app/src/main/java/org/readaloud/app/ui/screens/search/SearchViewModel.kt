package org.readaloud.app.ui.screens.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.repository.BookRepository
import javax.inject.Inject

enum class SearchStatus { Idle, Loading, Success, Error }

/** Error kinds mapped to localized strings in the UI (ViewModels stay context-free). */
enum class SearchErrorKind { NETWORK, GENERIC }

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
) {
    fun isBookmarked(book: Book) = bookmarkKey(book) in bookmarkedKeys

    /**
     * Display order for the list. Browse mode (blank query) applies [browseSort]
     * over the books loaded so far; new pages merge in and re-sort. Text queries
     * keep relevance order untouched.
     */
    /**
     * Display order. The server source arrives in the server's own order
     * (addedAt/title/author via query params), so client-side sorting is
     * bypassed for it; public sources keep the persisted browse sort.
     */
    fun displayBooks(): List<Book> =
        if (source == BookSource.ABS_SERVER) books else sortedBrowse(books, browseSort, query.isBlank())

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
val AKNINGA_SECTIONS = listOf(
    "fantasy" to "Фантастика, фэнтези",
    "detective" to "Детективы, триллеры",
    "roman" to "Роман, проза",
    "uzhasy_mistika" to "Ужасы, мистика",
    "classic" to "Классика",
    "psihologiya" to "Психология, философия",
    "audiospektakli" to "Аудиоспектакли",
    "priklucheniya" to "Приключения",
    "istoriya" to "История",
    "ranobe" to "Ранобэ, новеллы",
    "nauchno_populyarnye" to "Научно-популярное",
    "humor" to "Юмор, сатира",
    "spirituality" to "Эзотерика",
    "business" to "Бизнес",
    "obuchenie" to "Обучение",
    "detskie" to "Аудиосказки и рассказы для детей",
    "biography" to "Биографии, мемуары",
    "raznoe" to "Разное",
    "health" to "Медицина, здоровье",
    "inostrannie" to "На иностранных языках",
    "religion" to "Религия",
    "travel" to "Путешествия",
    "poeziya" to "Поэзия",
    "skazki" to "Сказки",
)

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
    private val savedSearchRepository: org.readaloud.app.domain.repository.SavedSearchRepository,
    private val entitySearchRepository: org.readaloud.app.domain.repository.EntitySearchRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private var currentPage = 0

    private var sourceInitialized = false

    init {
        viewModelScope.launch {
            bookRepository.getBookmarks()
                .collect { books ->
                    _uiState.update { it.copy(bookmarkedKeys = books.map { b -> SearchUiState.bookmarkKey(b) }.toSet()) }
                }
        }
        // Default source from settings: AUTO resolves by device language (ru -> akniga)
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                if (!sourceInitialized) {
                    sourceInitialized = true
                    val resolved = when (settings.preferredSource) {
                        org.readaloud.app.domain.model.SourcePreference.LIBRIVOX -> BookSource.LIBRIVOX
                        org.readaloud.app.domain.model.SourcePreference.AKNINGA -> BookSource.AKNINGA
                        // The server source only resolves when a server is configured;
                        // otherwise fall back to the AUTO rule.
                        org.readaloud.app.domain.model.SourcePreference.ABS_SERVER ->
                            if (settings.absUrl.isNotBlank()) BookSource.ABS_SERVER
                            else if (java.util.Locale.getDefault().language == "ru") BookSource.AKNINGA else BookSource.LIBRIVOX
                        org.readaloud.app.domain.model.SourcePreference.INTERNET_ARCHIVE ->
                            BookSource.INTERNET_ARCHIVE
                        org.readaloud.app.domain.model.SourcePreference.AUTO ->
                            if (java.util.Locale.getDefault().language == "ru") BookSource.AKNINGA else BookSource.LIBRIVOX
                    }
                    _uiState.update { it.copy(source = resolved) }
                    loadNewReleases()
                }
                _uiState.update { it.copy(serverConfigured = settings.absUrl.isNotBlank()) }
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
    fun prefillGenre(source: BookSource, genre: String) {
        if (_uiState.value.source != source) {
            onSourceSelected(source)
        }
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
                    source = state.source,
                    genres = state.activeGenres.toList(),
                    sort = state.browseSort,
                ),
            )
        }
    }

    /** Rerun a saved query: apply its source and text, then search. */
    fun onRerunSavedQuery(query: org.readaloud.app.domain.model.SavedSearchQuery) {
        _uiState.update { it.copy(searchVisible = true) }
        if (query.source != null && query.source != _uiState.value.source) {
            sourceInitialized = true
            _uiState.update { it.copy(source = query.source) }
        }
        if (query.text.isNotBlank()) {
            onQueryChanged(query.text)
        } else {
            onSearchSubmitted()
        }
    }

    fun onSourceSelected(source: BookSource) {
        if (_uiState.value.source == source) return
        sourceInitialized = true // manual choice wins over settings resolution
        // Genre chips are LibriVox-specific; clear any genre selection on switch.
        // The IA audio-type filter resets too: it belongs to the IA source.
        _uiState.update {
            it.copy(
                source = source,
                activeGenres = emptySet(),
                iaAudioType = org.readaloud.app.domain.model.IaAudioType.ALL,
            )
        }
        retry()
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
            } else if (state.query.isNotBlank()) {
                // Query mode: paginate the search itself (the feed used to be
                // appended to search results here).
                search(state.query, page = page)
            } else {
                // Idle browse: append the next feed page
                _uiState.update { it.copy(isLoadingMore = true) }
                runCatching {
                    bookRepository.getNewReleases(state.source, page = page)
                }.onSuccess { books ->
                    _uiState.update { s ->
                        val merged = (s.books + books).distinctBy { SearchUiState.bookmarkKey(it) }
                        s.copy(
                            books = merged,
                            isLoadingMore = false,
                            canLoadMore = books.isNotEmpty(),
                        )
                    }
                    currentPage = page
                }.onFailure {
                    _uiState.update { it.copy(isLoadingMore = false) }
                }
            }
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
        if (append) {
            _uiState.update { it.copy(isLoadingMore = true) }
        } else {
            _uiState.update {
                it.copy(status = SearchStatus.Loading, errorKind = null, books = emptyList())
            }
        }
        val source = _uiState.value.source
        val merged = mutableListOf<Book>()
        var anyPageFull = false
        var firstError: Throwable? = null
        for (genre in genres) {
            runCatching {
                bookRepository.search(
                    SearchQuery(query = "", source = source, genre = genre, page = page)
                )
            }.onSuccess { books ->
                if (books.size >= SearchUiState.PAGE_SIZE) anyPageFull = true
                merged.addAll(books)
            }.onFailure { e ->
                if (firstError == null) firstError = e
            }
        }
        val unique = merged.distinctBy { SearchUiState.bookmarkKey(it) }
        if (firstError != null && unique.isEmpty()) {
            _uiState.update {
                it.copy(status = SearchStatus.Error, errorKind = errorKindOf(firstError!!), isLoadingMore = false)
            }
            return
        }
        _uiState.update { s ->
            val books = if (append) {
                (s.books + unique).distinctBy { SearchUiState.bookmarkKey(it) }
            } else {
                unique
            }
            s.copy(
                status = SearchStatus.Success,
                books = books,
                isLoadingMore = false,
                canLoadMore = anyPageFull,
            )
        }
        currentPage = page
    }

    /**
     * Text search. [page] > 0 appends the next page (query-mode pagination;
     * the load-more path used to append feed pages to search results here).
     */
    private suspend fun search(query: String, page: Int = 0) {
        val append = page > 0
        if (!append) {
            _uiState.update {
                it.copy(
                    status = SearchStatus.Loading,
                    errorKind = null,
                    books = emptyList(),
                    activeGenres = emptySet(),
                    entityResults = null,
                )
            }
        } else {
            _uiState.update { it.copy(isLoadingMore = true) }
        }
        val state = _uiState.value
        val source = state.source
        runCatching {
            bookRepository.search(
                SearchQuery(
                    query = query,
                    source = source,
                    page = page,
                    audioType = state.iaAudioType,
                ),
            )
        }.onSuccess { books ->
            _uiState.update {
                val merged = if (append) {
                    (it.books + books).distinctBy { b -> SearchUiState.bookmarkKey(b) }
                } else {
                    books
                }
                it.copy(
                    status = SearchStatus.Success,
                    books = merged,
                    canLoadMore = books.size >= SearchUiState.PAGE_SIZE,
                    isLoadingMore = false,
                )
            }
            currentPage = page
        }.onFailure { e ->
            _uiState.update {
                it.copy(
                    status = SearchStatus.Error,
                    errorKind = errorKindOf(e),
                    isLoadingMore = false,
                )
            }
        }
        if (append) return
        // Entity search rides the same cancellable job: a newer query (debounce
        // or source switch) cancels this one, so the newest query always wins.
        if (entitySearchRepository.supports(source)) {
            val entityResults = entitySearchRepository.search(query, source)
            _uiState.update { it.copy(entityResults = entityResults) }
        }
    }

    private suspend fun loadNewReleases() {
        _uiState.update {
            it.copy(
                status = SearchStatus.Loading,
                errorKind = null,
                books = emptyList(),
                activeGenres = emptySet(),
                entityResults = null,
            )
        }
        runCatching {
            bookRepository.getNewReleases(_uiState.value.source)
        }.onSuccess { books ->
            _uiState.update {
                it.copy(
                    status = SearchStatus.Success,
                    books = books,
                    // Browse feeds paginate; an empty page means the feed is exhausted
                    canLoadMore = books.isNotEmpty(),
                )
            }
            currentPage = 0
        }.onFailure { e ->
            _uiState.update { it.copy(status = SearchStatus.Error, errorKind = errorKindOf(e)) }
        }
    }

    private fun errorKindOf(e: Throwable): SearchErrorKind = when {
        e is java.io.IOException -> SearchErrorKind.NETWORK
        else -> SearchErrorKind.GENERIC
    }

    private companion object {
        const val DEBOUNCE_MS = 300L
    }
}