package org.readaloud.app.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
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

    /** Copy jobs for the Downloaded-tab queue. */
    val copyJobs: StateFlow<List<org.readaloud.app.domain.model.ServerCopy>> =
        serverCopyRepository.observeCopies()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val settings: StateFlow<org.readaloud.app.domain.model.AppSettings> =
        settingsRepository.settings
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), org.readaloud.app.domain.model.AppSettings())

    /**
     * F4.9 (M20): the copy queue's per-job status text combines the job, the
     * Wi-Fi setting and the LIVE network flow, so a gated COPYING job shows
     * "Waiting for Wi-Fi" the moment the constraint is unmet (and clears when
     * Wi-Fi returns) - not on the next manual refresh.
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
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    data class CopyQueueRow(
        val copy: org.readaloud.app.domain.model.ServerCopy,
        /** The queue NAMES the failure reason (F4.9), not a bare "failed". */
        val labelRes: Int,
    )

    /**
     * F4.9: the queue's status label. A COPYING job gated on Wi-Fi with Wi-Fi
     * absent shows "Waiting for Wi-Fi"; every terminal FAILED_* status names
     * its reason.
     */
    private fun statusLabel(
        copy: org.readaloud.app.domain.model.ServerCopy,
        wifiOnly: Boolean,
        onWifi: Boolean,
    ): Int = when {
        copy.status == org.readaloud.app.domain.model.CopyStatus.COPYING &&
            wifiOnly && !onWifi -> R.string.abs_waiting_wifi
        copy.status == org.readaloud.app.domain.model.CopyStatus.COPYING -> R.string.abs_copying
        copy.status == org.readaloud.app.domain.model.CopyStatus.COPIED -> R.string.abs_copied
        copy.status == org.readaloud.app.domain.model.CopyStatus.FAILED_FORBIDDEN -> R.string.abs_failed_forbidden
        copy.status == org.readaloud.app.domain.model.CopyStatus.FAILED_NOT_FOUND -> R.string.abs_failed_not_found
        copy.status == org.readaloud.app.domain.model.CopyStatus.FAILED_AUTH -> R.string.abs_failed_auth
        copy.status == org.readaloud.app.domain.model.CopyStatus.FAILED_INCONCLUSIVE -> R.string.abs_failed_inconclusive
        else -> R.string.abs_failed
    }

    /** The trash badge counts position rows (design 2.2), matching the trash
     *  list; the entry is hidden at zero. */
    val trashCount: StateFlow<Int> =
        playbackRepository.observeTrashed()
            .map { it.size }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Sync queue-label helper: gated jobs show "Waiting for Wi-Fi". */
    fun isWaitingForWifi(copy: org.readaloud.app.domain.model.ServerCopy): Boolean {
        if (copy.status != org.readaloud.app.domain.model.CopyStatus.COPYING) return false
        return settings.value.absWifiOnly && !networkMonitor.isOnWifi()
    }

    fun retryCopyFor(bookKey: String) {
        copyJobs.value.firstOrNull { it.bookKey == bookKey }?.let(::retryCopy)
    }

    /** Retry affordance: every terminal FAILED_* status offers Retry (F4.9). */
    fun isRetryable(status: org.readaloud.app.domain.model.CopyStatus): Boolean =
        status == org.readaloud.app.domain.model.CopyStatus.FAILED ||
            status == org.readaloud.app.domain.model.CopyStatus.FAILED_FORBIDDEN ||
            status == org.readaloud.app.domain.model.CopyStatus.FAILED_NOT_FOUND ||
            status == org.readaloud.app.domain.model.CopyStatus.FAILED_AUTH ||
            status == org.readaloud.app.domain.model.CopyStatus.FAILED_INCONCLUSIVE

    fun retryCopy(copy: org.readaloud.app.domain.model.ServerCopy) {
        viewModelScope.launch {
            val wifiOnly = settingsRepository.settings.first().absWifiOnly
            org.readaloud.app.data.download.AbsCopyWorker.enqueue(
                context = context,
                bookKey = copy.bookKey,
                bookId = copy.bookId,
                source = copy.source,
                title = copy.title,
                author = copy.author,
                keepLocal = false,
                wifiOnly = wifiOnly,
            )
        }
    }

    fun cancelCopy(copy: org.readaloud.app.domain.model.ServerCopy) {
        org.readaloud.app.data.download.AbsCopyWorker.cancel(context, copy.bookKey)
        viewModelScope.launch { serverCopyRepository.delete(copy.bookKey) }
    }

    val rows: StateFlow<List<LibraryRow>> =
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