// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.data.download.DownloadReconcileReporter
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DownloadWorkUi
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import javax.inject.Inject

data class DownloadsUiState(
    val items: List<DownloadRow> = emptyList(),
    val usedBytes: Long = 0,
    val limitBytes: Long = 0,
    /**
     * F4.6: space the start-up reconciler freed, reported ONCE - the screen
     * shows a snackbar and then clears the value.
     */
    val reclaimedBytes: Long? = null,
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
    /**
     * F4.3 (A31): live WorkManager state of the book's download chain - a
     * progress bar while running or queued, Retry and Cancel when failed.
     * Books with only in-flight work and no downloaded chapters yet are
     * listed through [work] as well.
     */
    val work: DownloadWorkUi? = null,
)

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val downloadRepository: DownloadRepository,
    private val playbackRepository: PlaybackRepository,
    private val reconcileReporter: DownloadReconcileReporter,
) : ViewModel() {

    val uiState: StateFlow<DownloadsUiState> =
        combine(
            downloadRepository.getDownloadedBooks(),
            downloadRepository.getCacheStats(),
            downloadRepository.observeActiveDownloadWork(),
            playbackRepository.observeAllPositions(),
            reconcileReporter.freedBytes,
        ) { books, stats, works, positions, freed ->
            // Design 4.2: the position join is a LIST-SURFACE join - it filters
            // removed positions, so a removed+downloaded row stops offering
            // removal while the download itself keeps it listed.
            val activeKeys = positions
                .filter { it.removedAt == null }
                .map { "${it.bookSource.name}:${it.bookId}" }
                .toSet()
            val workByKey = works.associateBy { "${it.source.name}:${it.bookId}" }
            val listedKeys = books.map { "${it.book.source.name}:${it.book.id}" }.toSet()
            val items = books.map { downloaded ->
                DownloadRow(
                    book = downloaded.book,
                    downloadedChapters = downloaded.downloadedChapters,
                    totalChapters = downloaded.totalChapters,
                    sizeBytes = downloaded.sizeBytes,
                    isPinned = downloaded.isPinned,
                    hasActivePosition = "${downloaded.book.source.name}:${downloaded.book.id}" in activeKeys,
                    work = workByKey["${downloaded.book.source.name}:${downloaded.book.id}"],
                )
            } +
                // In-flight downloads with nothing downloaded yet (F4.3): the
                // first units are running, so no row exists in the downloads
                // aggregate - the work state carries the book row.
                works.filter { work ->
                    work.key() !in listedKeys && work.book != null
                }.map { work ->
                    DownloadRow(
                        book = work.book!!,
                        downloadedChapters = 0,
                        totalChapters = 0,
                        sizeBytes = 0,
                        isPinned = false,
                        work = work,
                    )
                }
            DownloadsUiState(
                items = items,
                usedBytes = stats.usedBytes,
                limitBytes = stats.limitBytes,
                reclaimedBytes = freed,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsUiState())

    private fun DownloadWorkUi.key() = "${source.name}:$bookId"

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

    /** F4.3: cancel the book's download chain (both tags). */
    fun onCancelDownload(book: Book) {
        viewModelScope.launch { downloadRepository.cancelBook(book.id, book.source) }
    }

    /** F4.3: retry the failed download unit with the failure's chain shape. */
    fun onRetryDownload(row: DownloadRow) {
        val work = row.work ?: return
        val unitKey = work.failedUnitKey ?: return
        viewModelScope.launch {
            downloadRepository.retryUnit(row.book.id, row.book.source, unitKey, work.failedChain)
        }
    }

    /** F4.6: the screen has shown the reconciler's freed-space report. */
    fun onReclaimedShown() {
        reconcileReporter.consume()
    }
}
