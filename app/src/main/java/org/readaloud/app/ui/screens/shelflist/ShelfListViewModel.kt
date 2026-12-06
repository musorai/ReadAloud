package org.readaloud.app.ui.screens.shelflist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.SettingsRepository
import javax.inject.Inject

data class ShelfListUiState(
    val loading: Boolean = true,
    val books: List<Book> = emptyList(),
    val error: Boolean = false,
    val canLoadMore: Boolean = false,
    val isLoadingMore: Boolean = false,
)

/**
 * The full list behind a lane's "See all" (product doc section 3.4): the
 * paginated catalogue feed of the resolved source, in lane context. Paging
 * is bounded and append-only; a failed page keeps what already loaded.
 */
@HiltViewModel
class ShelfListViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ShelfListUiState())
    val uiState: StateFlow<ShelfListUiState> = _uiState.asStateFlow()

    private var page = 0
    private var source: BookSource = BookSource.LIBRIVOX

    init {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            val auto = if (Locale.getDefault().language == "ru") BookSource.AKNINGA else BookSource.LIBRIVOX
            source = when (settings.preferredSource) {
                SourcePreference.LIBRIVOX -> BookSource.LIBRIVOX
                SourcePreference.AKNINGA -> BookSource.AKNINGA
                SourcePreference.ABS_SERVER ->
                    if (settings.absUrl.isNotBlank()) BookSource.ABS_SERVER else auto
                SourcePreference.INTERNET_ARCHIVE -> BookSource.INTERNET_ARCHIVE
                SourcePreference.AUTO -> auto
            }
            loadPage(append = false)
        }
    }

    fun loadMore() {
        if (_uiState.value.canLoadMore && !_uiState.value.isLoadingMore) {
            loadPage(append = true)
        }
    }

    fun retry() {
        loadPage(append = false)
    }

    private fun loadPage(append: Boolean) {
        val target = if (append) page + 1 else 0
        viewModelScope.launch {
            _uiState.update {
                if (append) it.copy(isLoadingMore = true)
                else it.copy(loading = true, error = false)
            }
            runCatching { bookRepository.getNewReleases(source, page = target) }
                .onSuccess { books ->
                    page = target
                    _uiState.update { s ->
                        val merged = if (append) {
                            (s.books + books).distinctBy { "${it.source.name}:${it.id}" }
                        } else {
                            books
                        }
                        s.copy(
                            loading = false,
                            error = false,
                            books = merged,
                            canLoadMore = books.isNotEmpty(),
                            isLoadingMore = false,
                        )
                    }
                }
                .onFailure {
                    _uiState.update { s ->
                        s.copy(loading = false, isLoadingMore = false, error = !append || s.books.isEmpty())
                    }
                }
        }
    }
}