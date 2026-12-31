// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.readaloud.app.data.repository.LiveRatingLookup
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.model.WorkIdentity
import org.readaloud.app.domain.model.isPublished

/**
 * Bounded live title+author rating lookup for cards without a resolved published
 * rating from local pools/snapshots. Returns WORK-scope entries so cards render
 * them honestly under the `Book rating` tag (never a different narrator's recording score).
 * Private ABS books and YouTube items are never sent to public providers.
 */
internal suspend fun resolveMissingCardWorkRatings(
    books: List<Book>,
    index: RatingIndex,
    lookup: LiveRatingLookup,
    market: String,
    audibleAllowed: Boolean,
    limit: Int = 24,
): List<SourceRatingEntry> {
    if (!audibleAllowed || limit <= 0) return emptyList()
    val seenKeys = mutableSetOf<String>()
    val candidates = books.asSequence().filter { book ->
        book.source != BookSource.ABS_SERVER &&
            book.source != BookSource.YOUTUBE &&
            book.title.isNotBlank() &&
            !book.author.isNullOrBlank() &&
            index.resolveBook(book) == null
    }.filter { book ->
        seenKeys.add(cardRatingBookKey(book))
    }.take(limit).toList()

    if (candidates.isEmpty()) return emptyList()
    val semaphore = Semaphore(3)
    return coroutineScope {
        candidates.map { book ->
            async {
                semaphore.withPermit {
                    try {
                        lookup.audibleWorkRatingByTitle(book.title, book.author, market)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }.map { deferred -> deferred.await() }
            .filterNotNull()
            .filter { it.isPublished() }
    }
}

internal fun cardRatingBookKey(book: Book): String =
    WorkIdentity.normalizeTitle(book.title) + "|" +
        org.readaloud.app.domain.model.SeriesCrossMatcher.authorTokens(book.author).sorted().joinToString(",")
