// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.InterestGenreMatcher
import org.readaloud.app.domain.model.byPublishedRating
import org.readaloud.app.domain.model.qualifiesForTopRated

/**
 * Shared Top rated contract for Discover shelves and the full Top by source page:
 * only published, vote-qualified ratings; only items matching selected interests
 * (never unverified genre labels); sorted by published rating rather than provider feed.
 */
internal fun filterAndSortTopRated(
    items: List<SourceShelfItem>,
    interestGenreIds: Set<String>,
    ratingFor: (SourceShelfItem) -> AttributedRating? = { it.rating },
): List<SourceShelfItem> = items
    .filter { item ->
        val rating = ratingFor(item)?.takeIf { it.qualifiesForTopRated() } ?: return@filter false
        val interestOk = when (item) {
            is SourceShelfItem.External -> InterestGenreMatcher.matchesListing(item.listing, interestGenreIds)
            is SourceShelfItem.Connected -> InterestGenreMatcher.matchesBook(item.book, interestGenreIds)
        }
        interestOk
    }
    .sortedWith(
        byPublishedRating { item: SourceShelfItem -> checkNotNull(ratingFor(item)) }
            .thenBy { it.key },
    )
    .map { item ->
        if (item is SourceShelfItem.External) item.copy(detailRank = null) else item
    }
