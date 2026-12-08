package org.readaloud.app.domain.model

/**
 * Plans the Continue Your Series shelf (plan Task 13.4): one eligible next
 * instalment per active series. Pure and provider-scoped; every rule is
 * honest about what the data supports:
 *
 * - [Candidate.books] arrives in the provider's own order (the server's
 *   CAST(sequence) ordering); the planner never re-orders or re-numbers.
 * - The eligible instalment is the first book that is not finished and not
 *   marked read-elsewhere. Partial series knowledge is fine: a row is only
 *   planned from books the app actually knows; completeness is never invented.
 * - A series whose current book appears among its known instalments is
 *   suppressed (the listener is already inside that series).
 * - Explicitly skipped series are excluded until un-skipped (reversible).
 * - Same-name series on different sources stay distinct: [Candidate.seriesId]
 *   carries the provider-scoped identity, never the name.
 */
object ContinueSeriesPlanner {

    data class Candidate(
        val seriesId: String,
        val seriesName: String,
        val source: BookSource,
        val books: List<Book>,
    )

    data class Planned(
        val seriesId: String,
        val seriesName: String,
        val book: Book,
    )

    fun bookKey(book: Book): String = "${book.source.name}:${book.id}"

    /**
     * [currentBookKey] is the most recently played book, if any. A book is
     * planned at most once across the whole lane (H20): the same instalment
     * surfaced by two series listings (own + merged partner, overlapping
     * series) appears under its first eligible series only, and duplicate
     * rows can never collide on a Compose lazy-list key.
     */
    fun plan(
        candidates: List<Candidate>,
        finishedKeys: Set<String>,
        readElsewhereKeys: Set<String>,
        currentBookKey: String?,
        skippedSeriesIds: Set<String>,
    ): List<Planned> = candidates
        .filter { it.seriesId !in skippedSeriesIds }
        .filter { candidate ->
            currentBookKey == null ||
                candidate.books.none { bookKey(it) == currentBookKey }
        }
        .mapNotNull { candidate ->
            val next = candidate.books.firstOrNull {
                bookKey(it) !in finishedKeys && bookKey(it) !in readElsewhereKeys
            }
            next?.let { Planned(candidate.seriesId, candidate.seriesName, it) }
        }
        .distinctBy { bookKey(it.book) }
}