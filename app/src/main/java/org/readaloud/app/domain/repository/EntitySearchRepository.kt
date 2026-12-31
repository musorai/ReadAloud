// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.EntityBooksPage
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.EntitySearchResults

/**
 * Entity search over the sources that support it (product doc section 4.1).
 * A source without entity search is never silently substituted: [supports]
 * gates the fan-out and unsupported requests report, never broaden.
 */
interface EntitySearchRepository {
    fun supports(source: BookSource): Boolean
    suspend fun search(query: String, source: BookSource): EntitySearchResults
    suspend fun booksFor(target: EntityRefTarget): EntityBooksPage
    suspend fun booksFor(target: EntityRefTarget, page: Int): EntityBooksPage =
        error("No continuation for ${target.source} page $page")

    /**
     * Genres the source can actually filter on (Explore Genres lane and the
     * search chip bar). An empty list means the source offers no genre
     * vocabulary; the lane hides rather than inventing one.
     */
    suspend fun genreSuggestions(source: BookSource): List<String>
}