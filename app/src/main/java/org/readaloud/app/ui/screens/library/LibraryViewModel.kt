// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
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
    /** Copy state on the server, or null when this book was never copied. */
    val serverStatus: org.readaloud.app.domain.model.CopyStatus? = null,
    /** True when the book lives on the server (source is the server). */
    val isServerSource: Boolean = false,
) {
    val key: String get() = "${book.source.name}:${book.id}"
}

/**
 * The Retry affordance: every terminal FAILED_* status (and the scan-pending
 * state) offers Retry (F4.9); a user Retry of FAILED_PENDING_SCAN turns back
 * into a lookup poll, never an upload.
 */
fun isRetryable(status: org.readaloud.app.domain.model.CopyStatus): Boolean =
    status == org.readaloud.app.domain.model.CopyStatus.FAILED ||
        status == org.readaloud.app.domain.model.CopyStatus.FAILED_FORBIDDEN ||
        status == org.readaloud.app.domain.model.CopyStatus.FAILED_NOT_FOUND ||
        status == org.readaloud.app.domain.model.CopyStatus.FAILED_AUTH ||
        status == org.readaloud.app.domain.model.CopyStatus.FAILED_INCONCLUSIVE ||
        status == org.readaloud.app.domain.model.CopyStatus.FAILED_PENDING_SCAN

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val playbackRepository: PlaybackRepository,
    private val downloadRepository: DownloadRepository,
    private val serverCopyRepository: org.readaloud.app.domain.repository.ServerCopyRepository,
    private val settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
    private val networkMonitor: org.readaloud.app.data.remote.NetworkMonitor,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : ViewModel() {

    val savedOnly = MutableStateFlow(false)

    fun toggleSavedOnly() {
        savedOnly.value = !savedOnly.value
    }

    val settings: StateFlow<org.readaloud.app.domain.model.AppSettings> =
        settingsRepository.settings
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), org.readaloud.app.domain.model.AppSettings())

    /**
     * F4.9 (M20): the copy queue's per-job status text combines the job, the
     * Wi-Fi setting, the LIVE network flow and the copy work states, so a
     * gated COPYING job that is still ENQUEUED shows "Waiting for Wi-Fi" the
     * moment the constraint is unmet (and clears when Wi-Fi returns) - a
     * RUNNING job shows "Copying". The label NAMES the failure reason for
     * every terminal state.
     */
    val copyQueue: StateFlow<List<CopyQueueRow>> =
        combine(
            serverCopyRepository.observeCopies(),
            settingsRepository.settings,
            networkMonitor.isOnWifiFlow,
        ) { jobs, settingsValue, onWifi ->
            jobs.map { copy ->
                CopyQueueRow(
                    copy = copy,
                    labelRes = statusLabel(
                        copy = copy,
                        wifiOnly = settingsValue.absWifiOnly,
                        onWifi = onWifi,
                    ),
                    isWaitingForWifi = isWaitingForWifi(copy, settingsValue.absWifiOnly, onWifi),
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    data class CopyQueueRow(
        val copy: org.readaloud.app.domain.model.ServerCopy,
        /** The queue NAMES the failure reason (F4.9), not a bare "failed". */
        val labelRes: Int,
        /** The gated job's constraint is unmet: "Waiting for Wi-Fi" (M8). */
        val isWaitingForWifi: Boolean = false,
    )

    /**
     * F4.9: the queue's status label. A COPYING job gated on Wi-Fi whose work
     * is still ENQUEUED shows "Waiting for Wi-Fi"; a RUNNING one shows
     * "Copying"; every terminal status names its reason.
     */
    private fun statusLabel(
        copy: org.readaloud.app.domain.model.ServerCopy,
        wifiOnly: Boolean,
        onWifi: Boolean,
    ): Int = when {
        isWaitingForWifi(copy, wifiOnly, onWifi) -> R.string.abs_waiting_wifi
        copy.status == org.readaloud.app.domain.model.CopyStatus.COPYING ||
            copy.status == org.readaloud.app.domain.model.CopyStatus.UPLOAD_SENT -> R.string.abs_copying
        copy.status == org.readaloud.app.domain.model.CopyStatus.COPIED -> R.string.abs_copied
        // The re-check round (minor 6): the chapters-missing state is a
        // copied-family state - its own label, and no Retry (isRetryable
        // excludes it; the server badge shows the copied glyph).
        copy.status == org.readaloud.app.domain.model.CopyStatus.COPIED_CHAPTERS_MISSING ->
            R.string.abs_copied_chapters_missing
        copy.status == org.readaloud.app.domain.model.CopyStatus.FAILED_PENDING_SCAN -> R.string.abs_failed_pending_scan
        copy.status == org.readaloud.app.domain.model.CopyStatus.FAILED_FORBIDDEN -> R.string.abs_failed_forbidden
        copy.status == org.readaloud.app.domain.model.CopyStatus.FAILED_NOT_FOUND -> R.string.abs_failed_not_found
        copy.status == org.readaloud.app.domain.model.CopyStatus.FAILED_AUTH -> R.string.abs_failed_auth
        copy.status == org.readaloud.app.domain.model.CopyStatus.FAILED_INCONCLUSIVE -> R.string.abs_failed_inconclusive
        else -> R.string.abs_failed
    }

    /**
     * M8: "Waiting for Wi-Fi" derives from the same UNMETERED notion as the
     * work's constraint: a COPYING/UPLOAD_SENT job under a Wi-Fi-only setting
     * while the network is metered is waiting (the work itself is gated by
     * the UNMETERED constraint, so it cannot be RUNNING in that state).
     */
    private fun isWaitingForWifi(
        copy: org.readaloud.app.domain.model.ServerCopy,
        wifiOnly: Boolean,
        onWifi: Boolean,
    ): Boolean =
        (copy.status == org.readaloud.app.domain.model.CopyStatus.COPYING ||
            copy.status == org.readaloud.app.domain.model.CopyStatus.UPLOAD_SENT) &&
            wifiOnly && !onWifi

    /** The trash badge counts position rows (design 2.2), matching the trash
     *  list; the entry is hidden at zero. */
    val trashCount: StateFlow<Int> =
        playbackRepository.observeTrashed()
            .map { it.size }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun retryCopyFor(bookKey: String) {
        copyQueue.value.firstOrNull { it.copy.bookKey == bookKey }?.let { retryCopy(it.copy) }
    }

    fun retryCopy(copy: org.readaloud.app.domain.model.ServerCopy) {
        viewModelScope.launch {
            val settings = settingsRepository.settings.first()
            val wifiOnly = settings.absWifiOnly
            // The re-check round (blocker 1): the marker-protecting mark. A
            // row that is UPLOAD_SENT or FAILED_PENDING_SCAN keeps its status
            // - the enqueue below starts a worker run that READS the row and
            // goes poll-only, so no Retry can produce a second upload.
            serverCopyRepository.markCopyingUnlessSent(
                copy.copy(status = org.readaloud.app.domain.model.CopyStatus.COPYING),
            )
            org.readaloud.app.data.download.AbsCopyWorker.enqueue(
                context = context,
                bookKey = copy.bookKey,
                bookId = copy.bookId,
                source = copy.source,
                title = copy.title,
                author = copy.author,
                keepLocal = false,
                wifiOnly = wifiOnly,
                destination = org.readaloud.app.data.download.AbsCopyDestination(
                    serverUrl = settings.absUrl,
                    libraryId = settings.absLibraryId,
                    folderId = settings.absFolderId,
                ),
            )
        }
    }

    fun cancelCopy(copy: org.readaloud.app.domain.model.ServerCopy) {
        org.readaloud.app.data.download.AbsCopyWorker.cancel(context, copy.bookKey)
        viewModelScope.launch {
            // The re-check round (blocker 2) + the marker-edge-cases round:
            // the ROW decides, not this UI snapshot - the conditional DAO
            // delete keeps an UPLOAD_SENT or FAILED_PENDING_SCAN row (the
            // send may still be scanning), and such a row ends
            // FAILED_PENDING_SCAN; only a non-marker row is deleted.
            val deleted = serverCopyRepository.deleteUnlessMarked(copy.bookKey)
            if (!deleted) {
                // Nothing deleted: either a marker row survived (end it
                // FAILED_PENDING_SCAN) or the row is already gone (the
                // worker's own cleanup removed a COPYING row first) - an
                // absent row must stay absent, or a book that was never sent
                // would be stuck polling for a scan that cannot come.
                val current = serverCopyRepository.get(copy.bookKey)
                if (current != null &&
                    (current.status == org.readaloud.app.domain.model.CopyStatus.UPLOAD_SENT ||
                        current.status == org.readaloud.app.domain.model.CopyStatus.FAILED_PENDING_SCAN)
                ) {
                    serverCopyRepository.upsert(
                        current.copy(status = org.readaloud.app.domain.model.CopyStatus.FAILED_PENDING_SCAN),
                    )
                }
            }
        }
    }

    private val allRows: StateFlow<List<LibraryRow>> =
        combine(
            bookRepository.getBookmarks(),
            playbackRepository.observeContinueListening(includeFinished = true),
            downloadRepository.getDownloadedBooks(),
            serverCopyRepository.observeCopies(),
        ) { bookmarks, continueItems, downloads, copies ->
            val copiesByKey = copies.associateBy { it.bookKey }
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
            // Continue-listing removal design 4.2: the continue merge filters
            // removed books (the second of the two filtering list surfaces).
            // A removed+downloaded/bookmarked book keeps its row from the
            // downloads/bookmarks loop above/below - without continue progress
            // and without the continue sort key (design 2.1 reorder); a
            // removed book with neither leaves the list until restored.
            continueItems.filter { it.position.removedAt == null }.forEach { c ->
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
                    .thenBy { it.book.title },
            ).map { row ->
                row.copy(
                    serverStatus = copiesByKey[row.key]?.status,
                    isServerSource = row.book.source == BookSource.ABS_SERVER,
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val rows: StateFlow<List<LibraryRow>> =
        combine(allRows, savedOnly) { rows, saved ->
            if (saved) rows.filter { it.isBookmarked } else rows
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun removeBookmark(book: Book) {
        viewModelScope.launch {
            bookRepository.setBookmarked(book, false)
        }
    }

    /**
     * Continue-listing removal (design 2.1): the book leaves the continue
     * membership with its saved position parked in the trash. A row that keeps
     * another membership (bookmark/download) stays listed; a continue-only row
     * leaves the list. The caller shows the undo snackbar.
     */
    fun removeFromContinue(book: Book) {
        viewModelScope.launch { playbackRepository.removeFromContinue(book.id, book.source) }
    }

    /** Snackbar undo of [removeFromContinue]: clears the removal mark. */
    fun undoRemoval(book: Book) {
        viewModelScope.launch { playbackRepository.restoreFromContinue(book.id, book.source) }
    }
}