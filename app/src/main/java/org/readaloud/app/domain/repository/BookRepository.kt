// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage

interface BookRepository {
    /**
     * Search a source and return ONE page (review remediation F5.0). A failed
     * fetch throws; an offline short-circuit returns the cached page with
     * `fromCache = true` or throws - never an empty page. Implementations
     * serve fresh cached results within their TTL.
     */
    suspend fun search(query: SearchQuery): SourcePage

    /**
     * The browse/idle feed for [source]: newest releases first, per source.
     * [page] paginates the browse feed (LibriVox: newest-first window of 500,
     * curated to books with cover art; akniga: pages of /updated/).
     * Continuation follows [SourcePage.nextCursor] and [SourcePage.fullPage];
     * a failed fetch throws (review remediation F5.0).
     *
     * [languageOverride] (review round 2, major 4, H30): null = the source's
     * stored preference default, empty = ALL languages, non-empty = these
     * normalised tags - the same contract as [SearchQuery.languageOverride].
     * IA enforces natively (639-2 clause); LibriVox post-filters locally.
     */
    suspend fun getNewReleases(
        source: BookSource,
        page: Int = 0,
        languageOverride: List<String>? = null,
    ): SourcePage

    /**
     * The provider's popularity-sorted free-audiobook feed (NOT new releases):
     * ordered by the provider's own popularity signal, and callers must
     * preserve its native feed position. [page] is a 0-based page index.
     * The default returns an empty page, meaning the source does not support
     * such a feed. Continuation follows [SourcePage.nextCursor] and
     * [SourcePage.fullPage].
     */
    suspend fun getPopularFreeFeed(source: BookSource, page: Int = 0): SourcePage =
        SourcePage(books = emptyList())

    /** Full details including chapters. Caches to Room on success. */
    suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails

    fun getBookmarks(): Flow<List<Book>>

    suspend fun setBookmarked(book: Book, bookmarked: Boolean)

    /** Locally cached book row, if any. Used for offline library browsing. */
    suspend fun getCachedBook(bookId: String, source: BookSource): Book?

    /**
     * Book + chapters from the Room cache only (no network). Used by the Home
     * hero card and continue list, which must work offline. Null when the book
     * was never cached.
     */
    suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails?
}
