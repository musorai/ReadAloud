package org.readaloud.app.ui.screens.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import javax.inject.Inject

data class DownloadsUiState(
    val items: List<DownloadRow> = emptyList(),
    val usedBytes: Long = 0,
    val limitBytes: Long = 0,
)

data class DownloadRow(
    val book: Book,
    val downloadedChapters: Int,
    val totalChapters: Int,
    val sizeBytes: Long,
    val isPinned: Boolean,
    /**
     * Continue-listing removal (design 2.1/4.2): the row offers removal only
     * while it carries an ACTIVE saved position. The join FILTERS removedAt,
     * so a removed+downloaded row does not offer re-removal.
     */
    val hasActivePosition: Boolean = false,
)

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val downloadRepository: DownloadRepository,
    private val playbackRepository: PlaybackRepository,
) : ViewModel() {

    val uiState: StateFlow<DownloadsUiState> =
        combine(
            downloadRepository.getDownloadedBooks(),
            downloadRepository.getCacheStats(),
            playbackRepository.observeAllPositions(),
        ) { books, stats, positions ->
            // Design 4.2: the position join is a LIST-SURFACE join - it filters
            // removed positions, so a removed+downloaded row stops offering
            // removal while the download itself keeps it listed.
            val activeKeys = positions
                .filter { it.removedAt == null }
                .map { "${it.bookSource.name}:${it.bookId}" }
                .toSet()
            DownloadsUiState(
                items = books.map {
                    DownloadRow(
                        book = it.book,
                        downloadedChapters = it.downloadedChapters,
                        totalChapters = it.totalChapters,
                        sizeBytes = it.sizeBytes,
                        isPinned = it.isPinned,
                        hasActivePosition =
                            "${it.book.source.name}:${it.book.id}" in activeKeys,
                    )
                },
                usedBytes = stats.usedBytes,
                limitBytes = stats.limitBytes,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsUiState())

    /** Continue-listing removal (design 2.1): named op + snackbar undo. */
    fun removeFromContinue(book: Book) {
        viewModelScope.launch { playbackRepository.removeFromContinue(book.id, book.source) }
    }

    /** Snackbar undo of [removeFromContinue]: clears the removal mark. */
    fun undoRemoval(book: Book) {
        viewModelScope.launch { playbackRepository.restoreFromContinue(book.id, book.source) }
    }

    fun onDelete(book: Book) {
        viewModelScope.launch {
            downloadRepository.deleteDownload(book.id, book.source)
        }
    }

    fun onTogglePin(book: Book, pinned: Boolean) {
        viewModelScope.launch {
            downloadRepository.setPinned(book.id, book.source, pinned)
        }
    }
}