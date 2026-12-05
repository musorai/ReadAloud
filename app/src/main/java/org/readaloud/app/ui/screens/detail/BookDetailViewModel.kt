package org.readaloud.app.ui.screens.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import javax.inject.Inject

enum class DetailStatus { Loading, Success, Error }

data class BookDetailUiState(
    val status: DetailStatus = DetailStatus.Loading,
    val details: BookDetails? = null,
    val isBookmarked: Boolean = false,
    val resumePosition: PlaybackPosition? = null,
    val errorMessage: String? = null,
)

@HiltViewModel
class BookDetailViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val playbackRepository: PlaybackRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val bookId: String = savedStateHandle["bookId"] ?: error("bookId argument missing")
    val source: BookSource = runCatching { BookSource.valueOf(savedStateHandle["source"] ?: "") }
        .getOrDefault(BookSource.LIBRIVOX)

    private val _uiState = MutableStateFlow(BookDetailUiState())
    val uiState: StateFlow<BookDetailUiState> = _uiState.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            bookRepository.getBookmarks().collect { bookmarks ->
                _uiState.update {
                    it.copy(isBookmarked = bookmarks.any { b -> b.id == bookId && b.source == source })
                }
            }
        }
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update { it.copy(status = DetailStatus.Loading, errorMessage = null) }
            runCatching { bookRepository.getBookDetails(bookId, source) }
                .onSuccess { details ->
                    val position = playbackRepository.getPosition(bookId, source)
                    _uiState.update {
                        it.copy(
                            status = DetailStatus.Success,
                            details = details,
                            resumePosition = position,
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            status = DetailStatus.Error,
                            errorMessage = if (e is java.io.IOException) {
                                "Network error. Check your connection and try again."
                            } else {
                                "Could not load this book."
                            },
                        )
                    }
                }
        }
    }

    fun toggleBookmark() {
        val details = _uiState.value.details ?: return
        val bookmarked = _uiState.value.isBookmarked
        viewModelScope.launch {
            bookRepository.setBookmarked(details.book, !bookmarked)
        }
    }

}