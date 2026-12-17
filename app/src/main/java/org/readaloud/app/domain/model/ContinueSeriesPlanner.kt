package org.readaloud.app.domain.model

/**
 * Plans the Continue Your Series shelf (plan Task 13.4; review remediation
 * F8.5, H25/B5/B6): one eligible next instalment per active series. Pure and
 * provider-scoped; every rule is honest about what the data supports:
 *
 * - [Candidate.books] arrives merged per [SeriesMerge]: label-ordered across
 *   sources when BOTH sides carry position labels, provider-grouped
 *   otherwise. The planner never re-orders or re-numbers.
 * - Within the best-evidenced ordering the eligible instalment is the first
 *   book that is not finished and not marked read-elsewhere. Partial series
 *   knowledge is fine: a row is only planned from books the app actually
 *   knows; completeness is never invented.
 * - Cross-provider ambiguity is not guessed (K3.5): in a provider-grouped
 *   listing the partner section has no evidenced order against the own one -
 *   "a different narration's volume 1 after the last finished volume is a
 *   wrong next". The plan therefore comes from the OWN section; only when the
 *   merge interleaves (both sides labelled) does the next instalment cross
 *   sources. When the own section is exhausted and the ordering is ambiguous,
 *   the series is offered no guess at all (the series page shows the
 *   provider-grouped listing explicitly).
 * - [currentBookKey] suppresses a series only when that book is UNFINISHED
 *   (the listener is inside it); a finished current book still plans the
 *   series' next instalment.
 * - Explicitly skipped series are excluded until un-skipped (reversible).
 * - Same-name series on different sources stay distinct: [Candidate.seriesId]
 *   carries the provider-scoped identity, never the name.
 */
object ContinueSeriesPlanner {

    data class Candidate(
        val seriesId: String,
        val seriesName: String,
        /** The FOLLOWED source; every other source in [books] is a partner's. */
        val source: BookSource,
        val books: List<Book>,
        /** Raw rows can prove work completion even when a duplicate was merged out. */
        val recordings: List<Book> = books,
    )

    data class Planned(
        val seriesId: String,
        val seriesName: String,
        val book: Book,
        val missingVolume: Int? = null,
    )

    fun bookKey(book: Book): String = "${book.source.name}:${book.id}"

    /**
     * [currentBookKey] is the most recently played book, if any - the caller
     * passes it only while it is unfinished. A book is planned at most once
     * across the whole lane (H20): the same instalment surfaced by two
     * series listings (own + merged partner, overlapping series) appears
     * under its first eligible series only, and duplicate rows can never
     * collide on a Compose lazy-list key.
     */
    fun plan(
        candidates: List<Candidate>,
        finishedKeys: Set<String>,
        readElsewhereKeys: Set<String>,
        currentBookKey: String?,
        skippedSeriesIds: Set<String>,
        finishedWorkKeys: Set<String> = emptySet(),
    ): List<Planned> {
        val completedRecordings = finishedKeys + readElsewhereKeys
        val completedWorks = finishedWorkKeys + candidates.asSequence().flatMap { it.recordings.asSequence() }
            .filter { bookKey(it) in completedRecordings }.mapNotNull { it.workKey?.takeIf(String::isNotBlank) }.toSet()
        fun completed(book: Book) = bookKey(book) in completedRecordings ||
            book.workKey?.let { it in completedWorks } == true

        return candidates.asSequence()
            .filter { it.seriesId !in skippedSeriesIds }
            .filter { candidate ->
                currentBookKey == null || candidate.recordings.none { book ->
                    bookKey(book) == currentBookKey && !completed(book)
                }
            }
            .mapNotNull { candidate -> nextInstalment(candidate, ::completed) }
            .distinctBy { it.book.workKey?.takeIf(String::isNotBlank)?.let { key -> "work:$key" } ?: bookKey(it.book) }
            .toList()
    }

    private fun nextInstalment(candidate: Candidate, completed: (Book) -> Boolean): Planned? {
        val own = candidate.books.filter { it.source == candidate.source }
        val partner = candidate.books.filter { it.source != candidate.source }
        fun unread(book: Book) = !completed(book)
        val eligible = when {
            partner.isEmpty() -> own
            own.any { it.seriesPosition != null } && partner.any { it.seriesPosition != null } -> candidate.books
            else -> {
                // Unlabelled partner orders cannot tell us where to start. A
                // known completed work helps only when the partner's listing
                // itself gives a usable order and the listener progressed there.
                val ownNext = own.firstOrNull { unread(it) }
                if (ownNext != null) listOf(ownNext)
                else if (partner.any { completed(it) }) partner
                else emptyList()
            }
        }
        val next = eligible.firstOrNull { unread(it) } ?: return null
        return Planned(candidate.seriesId, candidate.seriesName, next, SeriesGaps.firstGapBefore(candidate.books, next))
    }
}
