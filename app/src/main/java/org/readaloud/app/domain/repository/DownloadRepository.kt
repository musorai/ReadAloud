// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CacheStats
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.DownloadWorkUi
import org.readaloud.app.domain.model.DownloadedBook

interface DownloadRepository {
    /**
     * Enqueue the whole-book download chain (review remediation plan F4.1):
     * the chapters are grouped into units that share one audio file; the chain
     * runs unit by unit with `KEY_CHAIN = true` (H13). When [copyAfter] is
     * true (M22, "Both"), the worker that completes the LAST unit enqueues
     * the copy to the server, which uploads the freshly downloaded files.
     */
    suspend fun downloadBook(bookId: String, source: BookSource, chapters: List<Chapter>, copyAfter: Boolean = false)

    /** Enqueue the download of the ONE unit that contains [chapter] (never chains). */
    suspend fun downloadChapter(chapter: Chapter)

    fun getDownloadedBooks(): Flow<List<DownloadedBook>>

    /**
     * Live WorkManager state per book tag, source included (F4.3, A31):
     * progress, queued and failed chains, books still downloading included.
     */
    fun observeActiveDownloadWork(): Flow<List<DownloadWorkUi>>

    /** Re-enqueue the failed unit [unitKey] with the shape the failure carried
     *  ([chain]): a single-chapter failure stays single, a book chain continues. */
    suspend fun retryUnit(bookId: String, source: BookSource, unitKey: String, chain: Boolean)

    /**
     * Cancel all in-flight work for a book, under BOTH tags: the source-scoped
     * `download:<source>:<bookId>` tag and the legacy `book:<id>` tag (F4.3/F4.4).
     */
    suspend fun cancelBook(bookId: String, source: BookSource)

    /**
     * Delete a book's download: cancels the work (both tags), waits for the
     * specific work ids to finish, clears the download FLAGS but KEEPS the
     * chapter rows and the book row (cached metadata backs Continue Listening
     * and offline detail views), then removes the book's files - every unit
     * path, orphan files included (F1.6/F4.4).
     */
    suspend fun deleteDownload(bookId: String, source: BookSource)

    suspend fun setPinned(bookId: String, source: BookSource, pinned: Boolean)

    /**
     * Evict least-recently-used downloads beyond the configured limit (F4.5).
     * Skips pinned books, the book the PlaybackSessionHolder holds, books with
     * queued or running work and the triggering book; runs once at app start
     * and after each completed unit.
     */
    suspend fun enforceCacheLimit(triggerBookId: String? = null, triggerSource: BookSource? = null)

    fun getCacheStats(): Flow<CacheStats>
}
