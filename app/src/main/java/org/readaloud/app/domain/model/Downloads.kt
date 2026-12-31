// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/** Per-chapter download progress, reported by the WorkManager worker chain (Task 4.1). */
sealed interface DownloadState {
    data object Queued : DownloadState
    data class Downloading(val chapterId: String, val fraction: Float) : DownloadState
    data object Completed : DownloadState
    data class Failed(val chapterId: String, val message: String) : DownloadState
}

data class DownloadedBook(
    val book: Book,
    val downloadedChapters: Int,
    val totalChapters: Int,
    val sizeBytes: Long,
    val isPinned: Boolean,
)

/**
 * Live WorkManager state of one book's download chain (review remediation plan
 * F4.3, finding A31), observed by the per-book tag that includes the source.
 * [progressPercent] is null while the work is queued; a failed chain carries
 * the STABLE unit key so Retry can re-enqueue exactly that unit.
 */
data class DownloadWorkUi(
    val bookId: String,
    val source: BookSource,
    /** The book row, resolved for rows the downloads list does not show yet. */
    val book: Book?,
    val progressPercent: Int?,
    val failed: Boolean,
    val failedUnitKey: String?,
    /** The chain shape the failure carried (minor 2): Retry re-enqueues like for like. */
    val failedChain: Boolean,
    /** Provider failure boundary carried by the worker's output data, when one exists. */
    val failureKind: String? = null,
)

data class CacheStats(
    val usedBytes: Long,
    val limitBytes: Long,
    val bookCount: Int,
)