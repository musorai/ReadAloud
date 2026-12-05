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
)

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val downloadRepository: DownloadRepository,
) : ViewModel() {

    val uiState: StateFlow<DownloadsUiState> =
        combine(
            downloadRepository.getDownloadedBooks(),
            downloadRepository.getCacheStats(),
        ) { books, stats ->
            DownloadsUiState(
                items = books.map {
                    DownloadRow(
                        book = it.book,
                        downloadedChapters = it.downloadedChapters,
                        totalChapters = it.totalChapters,
                        sizeBytes = it.sizeBytes,
                        isPinned = it.isPinned,
                    )
                },
                usedBytes = stats.usedBytes,
                limitBytes = stats.limitBytes,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsUiState())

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