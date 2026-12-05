package org.readaloud.app.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import javax.inject.Inject

enum class LibraryFilter { All, Downloaded }

data class LibraryItem(
    val book: Book,
    val position: PlaybackPosition?,
    val isDownloaded: Boolean,
)

data class LibraryUiState(
    val filter: LibraryFilter = LibraryFilter.All,
    val items: List<LibraryItem> = emptyList(),
    val undoItem: LibraryItem? = null,
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val playbackRepository: PlaybackRepository,
    private val downloadRepository: DownloadRepository,
) : ViewModel() {

    private val filter = MutableStateFlow(LibraryFilter.All)
    private val undoItem = MutableStateFlow<LibraryItem?>(null)

    val uiState: StateFlow<LibraryUiState> =
        combine(
            bookRepository.getBookmarks(),
            playbackRepository.observeAllPositions(),
            downloadRepository.getDownloadedBooks(),
            filter,
            undoItem,
        ) { bookmarks, positions, downloadedBooks, currentFilter, undo ->
            val downloadedKeys = downloadedBooks
                .filter { it.downloadedChapters > 0 }
                .map { "${it.book.source.name}:${it.book.id}" }
                .toSet()

            var items = bookmarks.map { book ->
                LibraryItem(
                    book = book,
                    position = positions.firstOrNull { it.bookId == book.id && it.bookSource == book.source },
                    isDownloaded = "${book.source.name}:${book.id}" in downloadedKeys,
                )
            }
            if (currentFilter == LibraryFilter.Downloaded) {
                items = items.filter { it.isDownloaded }
            }
            LibraryUiState(filter = currentFilter, items = items, undoItem = undo)
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            LibraryUiState(),
        )

    fun onFilterSelected(filter: LibraryFilter) {
        this.filter.value = filter
    }

    fun onRemoveBookmark(item: LibraryItem) {
        viewModelScope.launch {
            bookRepository.setBookmarked(item.book, false)
            undoItem.value = item
        }
    }

    fun onUndo() {
        val item = undoItem.value ?: return
        viewModelScope.launch {
            bookRepository.setBookmarked(item.book, true)
            undoItem.value = null
        }
    }

    fun onUndoDismissed() {
        undoItem.value = null
    }
}