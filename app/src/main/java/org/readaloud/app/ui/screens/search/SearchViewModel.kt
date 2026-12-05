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
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.repository.BookRepository
import javax.inject.Inject

enum class SearchStatus { Idle, Loading, Success, Error }

data class SearchUiState(
    val source: BookSource = BookSource.LIBRIVOX,
    val query: String = "",
    val activeGenre: String? = null,
    val status: SearchStatus = SearchStatus.Idle,
    val books: List<Book> = emptyList(),
    val errorMessage: String? = null,
    val canLoadMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val bookmarkedKeys: Set<String> = emptySet(),
) {
    fun isBookmarked(book: Book) = bookmarkKey(book) in bookmarkedKeys

    companion object {
        const val PAGE_SIZE = 20
        fun bookmarkKey(book: Book) = "${book.source.name}:${book.id}"
    }
}

/**
 * Verified-working genre names only - the API 500s on Mystery, Adventure, Children,
 * Thriller (plan Phase 2, live probe 2026-12-05).
 */
val VERIFIED_GENRES = listOf(
    "Drama", "Romance", "Science", "Poetry", "History", "Comedy", "Literary Fiction", "Biography",
)

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val bookRepository: BookRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private var currentPage = 0

    init {
        viewModelScope.launch {
            bookRepository.getBookmarks()
                .collect { books ->
                    _uiState.update { it.copy(bookmarkedKeys = books.map { b -> SearchUiState.bookmarkKey(b) }.toSet()) }
                }
        }
        viewModelScope.launch { loadNewReleases() }
    }

    fun onQueryChanged(text: String) {
        _uiState.update { it.copy(query = text, activeGenre = null) }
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

    fun onGenreSelected(genre: String) {
        searchJob?.cancel()
        _uiState.update { it.copy(query = "", activeGenre = genre) }
        viewModelScope.launch {
            _uiState.update { it.copy(status = SearchStatus.Loading, errorMessage = null, books = emptyList()) }
            runCatching {
                bookRepository.search(SearchQuery(query = "", source = _uiState.value.source, genre = genre))
            }.onSuccess { books ->
                _uiState.update {
                    it.copy(
                        status = SearchStatus.Success,
                        books = books,
                        canLoadMore = books.size >= SearchUiState.PAGE_SIZE,
                    )
                }
                currentPage = 0
            }.onFailure { e ->
                _uiState.update { it.copy(status = SearchStatus.Error, errorMessage = friendlyMessage(e)) }
            }
        }
    }

    fun onSourceSelected(source: BookSource) {
        // AKNINGA is disabled in the UI until Phase 5; guard anyway
        if (source == BookSource.AKNINGA) return
        if (_uiState.value.source == source) return
        _uiState.update { it.copy(source = source) }
        retry()
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.isLoadingMore || !state.canLoadMore) return
        val genre = state.activeGenre
        if (genre != null) return // genre browse does not paginate in MVP
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true) }
            val page = currentPage + 1
            runCatching {
                bookRepository.search(
                    SearchQuery(query = state.query, source = state.source, page = page)
                )
            }.onSuccess { books ->
                _uiState.update { s ->
                    val merged = (s.books + books).distinctBy { SearchUiState.bookmarkKey(it) }
                    s.copy(
                        books = merged,
                        isLoadingMore = false,
                        canLoadMore = books.size >= SearchUiState.PAGE_SIZE,
                    )
                }
                currentPage = page
            }.onFailure {
                _uiState.update { it.copy(isLoadingMore = false) }
            }
        }
    }

    fun retry() {
        val state = _uiState.value
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            when {
                state.activeGenre != null -> onGenreSelected(state.activeGenre!!)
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

    private suspend fun search(query: String) {
        _uiState.update {
            it.copy(status = SearchStatus.Loading, errorMessage = null, books = emptyList(), activeGenre = null)
        }
        runCatching {
            bookRepository.search(SearchQuery(query = query, source = _uiState.value.source))
        }.onSuccess { books ->
            _uiState.update {
                it.copy(
                    status = SearchStatus.Success,
                    books = books,
                    canLoadMore = books.size >= SearchUiState.PAGE_SIZE,
                )
            }
            currentPage = 0
        }.onFailure { e ->
            _uiState.update { it.copy(status = SearchStatus.Error, errorMessage = friendlyMessage(e)) }
        }
    }

    private suspend fun loadNewReleases() {
        _uiState.update { it.copy(status = SearchStatus.Loading, errorMessage = null, books = emptyList(), activeGenre = null) }
        runCatching {
            bookRepository.getNewReleases()
        }.onSuccess { books ->
            _uiState.update {
                it.copy(
                    status = SearchStatus.Success,
                    books = books,
                    // New releases list does not paginate in MVP
                    canLoadMore = false,
                )
            }
            currentPage = 0
        }.onFailure { e ->
            _uiState.update { it.copy(status = SearchStatus.Error, errorMessage = friendlyMessage(e)) }
        }
    }

    private fun friendlyMessage(e: Throwable): String = when {
        e is java.io.IOException -> "Network error. Check your connection and try again."
        else -> "Something went wrong. Try again."
    }

    private companion object {
        const val DEBOUNCE_MS = 300L
    }
}