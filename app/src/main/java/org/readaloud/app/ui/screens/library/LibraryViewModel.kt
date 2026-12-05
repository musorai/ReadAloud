package org.readaloud.app.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import javax.inject.Inject

/**
 * Library "All" tab: everything the user has touched - bookmarked, partially
 * played, or downloaded - deduped into one list. Books with a position sort
 * first (most recent first), then the rest alphabetically.
 */
data class LibraryRow(
    val book: Book,
    val isBookmarked: Boolean,
    val position: PlaybackPosition?,
    val chapterIndex: Int?,
    val chapterCount: Int,
    val progressFraction: Float?,
    val downloadedChapters: Int,
    val totalChapters: Int,
    val isPinned: Boolean,
    val sortKey: Long,
) {
    val key: String get() = "${book.source.name}:${book.id}"
}

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val playbackRepository: PlaybackRepository,
    private val downloadRepository: DownloadRepository,
) : ViewModel() {

    val rows: StateFlow<List<LibraryRow>> =
        combine(
            bookRepository.getBookmarks(),
            playbackRepository.observeContinueListening(includeFinished = true),
            downloadRepository.getDownloadedBooks(),
        ) { bookmarks, continueItems, downloads ->
            val byKey = HashMap<String, LibraryRow>()

            downloads.forEach { d ->
                byKey[d.book.source.name + ":" + d.book.id] = LibraryRow(
                    book = d.book,
                    isBookmarked = false,
                    position = null,
                    chapterIndex = null,
                    chapterCount = d.totalChapters,
                    progressFraction = null,
                    downloadedChapters = d.downloadedChapters,
                    totalChapters = d.totalChapters,
                    isPinned = d.isPinned,
                    sortKey = 0,
                )
            }
            continueItems.forEach { c ->
                val key = c.book.source.name + ":" + c.book.id
                val existing = byKey[key]
                byKey[key] = if (existing != null) {
                    existing.copy(
                        position = c.position,
                        chapterIndex = c.chapterIndex,
                        chapterCount = c.chapterCount,
                        progressFraction = c.progressFraction,
                        sortKey = c.position.updatedAt,
                    )
                } else {
                    LibraryRow(
                        book = c.book,
                        isBookmarked = false,
                        position = c.position,
                        chapterIndex = c.chapterIndex,
                        chapterCount = c.chapterCount,
                        progressFraction = c.progressFraction,
                        downloadedChapters = 0,
                        totalChapters = c.chapterCount,
                        isPinned = false,
                        sortKey = c.position.updatedAt,
                    )
                }
            }
            bookmarks.forEach { b ->
                val key = b.source.name + ":" + b.id
                val existing = byKey[key]
                byKey[key] = if (existing != null) {
                    existing.copy(isBookmarked = true)
                } else {
                    LibraryRow(
                        book = b,
                        isBookmarked = true,
                        position = null,
                        chapterIndex = null,
                        chapterCount = 0,
                        progressFraction = null,
                        downloadedChapters = 0,
                        totalChapters = 0,
                        isPinned = false,
                        sortKey = 0,
                    )
                }
            }

            byKey.values.sortedWith(
                compareByDescending<LibraryRow> { it.sortKey }
                    .thenBy { it.book.title }
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun removeBookmark(book: Book) {
        viewModelScope.launch {
            bookRepository.setBookmarked(book, false)
        }
    }
}