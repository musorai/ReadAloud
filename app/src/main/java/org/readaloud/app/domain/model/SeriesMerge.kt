// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/** Align provider positions only with a shared work and no contradictory positions. */
object SeriesMerge {
    fun compatibleOrder(own: List<Book>, other: List<Book>): Boolean {
        val left = own.mapNotNull(::positioned)
        val right = other.mapNotNull(::positioned)
        if (left.isEmpty() || right.isEmpty()) return false

        val shared = left.mapNotNull { it.first }.toSet() intersect right.mapNotNull { it.first }.toSet()
        if (shared.isEmpty() || other.groupBy(Book::source).values.any { listing ->
                listing.none { it.workKey in shared && positioned(it) != null }
            }
        ) return false
        if ((left + right).filter { it.first in shared }.groupBy { it.first }
                .any { (_, rows) -> rows.map { it.second }.distinct().size > 1 }
        ) return false

        // A position occupied by multiple providers needs verified work equivalence.
        return (own + other).mapNotNull { book ->
            positioned(book)?.let { (work, position) -> Triple(position, book.source, work) }
        }.groupBy { it.first }.values.all { entries ->
            entries.map { it.second }.distinct().size == 1 ||
                entries.map { it.third }.distinct().singleOrNull() != null
        }
    }

    fun merge(own: List<Book>, partner: List<Book>): List<Book> {
        val ownWorkKeys = own.mapNotNull { it.workKey?.takeIf(String::isNotBlank) }.toSet()
        val additional = partner.filterNot { it.workKey?.takeIf(String::isNotBlank) in ownWorkKeys }
        val primary = ordered(own)
        return if (compatibleOrder(own, partner)) {
            ordered(primary + additional)
        } else {
            primary + additional.groupBy(Book::source).values.flatMap(::ordered)
        }
    }

    private fun ordered(books: List<Book>): List<Book> =
        books.sortedBy { SeriesCrossMatcher.parsePosition(it.seriesPosition) ?: Double.MAX_VALUE }

    private fun positioned(book: Book): Pair<String?, Double>? =
        SeriesCrossMatcher.parsePosition(book.seriesPosition)?.let { position ->
            book.workKey?.takeIf(String::isNotBlank) to position
        }
}
