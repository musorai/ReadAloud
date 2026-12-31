// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.PlaybackPosition

interface PlaybackRepository {
    fun observePosition(bookId: String, source: org.readaloud.app.domain.model.BookSource): Flow<PlaybackPosition?>

    suspend fun getPosition(bookId: String, source: org.readaloud.app.domain.model.BookSource): PlaybackPosition?

    suspend fun savePosition(position: PlaybackPosition)

    suspend fun clearPosition(bookId: String, source: org.readaloud.app.domain.model.BookSource)

    /** Last-played book across all sources, for cold-open restore (Task 3.6). */
    suspend fun getMostRecentPosition(): PlaybackPosition?

    /** All saved positions, for library resume info. */
    fun observeAllPositions(): Flow<List<PlaybackPosition>>

    /**
     * Books with a saved position for the Home "Continue listening" list,
     * most recent first. Finished books (position within 30s of the final
     * chapter's end, or near the book end when chapter durations are unknown)
     * are excluded by default. Unknown chapter durations count as unfinished
     * (Phase 8). Library passes includeFinished = true.
     */
    fun observeContinueListening(includeFinished: Boolean = false): Flow<List<ContinueItem>>

    // --- Continue-listing removal & trash (design 4) ---

    /**
     * Removes a book from the continue list: the position row stays (progress
     * kept) with a removal mark. Periodic saves never clear the mark.
     */
    suspend fun removeFromContinue(bookId: String, source: org.readaloud.app.domain.model.BookSource)

    /** Restores a removed book to the continue list at its saved position. */
    suspend fun restoreFromContinue(bookId: String, source: org.readaloud.app.domain.model.BookSource)

    /**
     * Permanent deletion: erases the saved position row (progress gone).
     * Downloads, bookmarks and server copies are separate records and stay.
     */
    suspend fun permanentlyDelete(bookId: String, source: org.readaloud.app.domain.model.BookSource)

    /** Raw removed positions (count/badge). */
    fun observeTrashed(): Flow<List<PlaybackPosition>>

    /**
     * Removed books joined for the trash screen: title/author/progress/
     * finished come from the SAME continue-item computation as the list
     * (one progress implementation). Most recently removed first.
     */
    fun observeTrashedContinue(): Flow<List<ContinueItem>>

    /** Most recent ACTIVE position (skips removed books): cold open, mini-player fallback. */
    suspend fun getMostRecentActivePosition(): PlaybackPosition?

    /**
     * Stamps the book's last-played time (review remediation plan F2.5),
     * called by the playback service at play start through the repository
     * (the service never touches a DAO directly).
     */
    suspend fun touchLastPlayed(bookId: String, source: org.readaloud.app.domain.model.BookSource)
}