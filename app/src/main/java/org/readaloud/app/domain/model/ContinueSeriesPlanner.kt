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
    )

    data class Planned(
        val seriesId: String,
        val seriesName: String,
        val book: Book,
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
    ): List<Planned> = candidates
        .filter { it.seriesId !in skippedSeriesIds }
        .filter { candidate ->
            // The current book suppresses its series only while UNFINISHED:
            // a finished current book still plans the next instalment.
            currentBookKey == null ||
                candidate.books.none { book ->
                    bookKey(book) == currentBookKey && bookKey(book) !in finishedKeys
                }
        }
        .mapNotNull { candidate -> nextInstalment(candidate, finishedKeys, readElsewhereKeys) }
        .distinctBy { bookKey(it.book) }

    /**
     * The next eligible instalment of one series, honoring the merge's
     * ordering evidence (K3.5): cross-source only when both sides labelled
     * the listing (interleaved); otherwise the own section alone - and when
     * the own section is exhausted under ambiguous ordering, no guess.
     */
    private fun nextInstalment(
        candidate: Candidate,
        finishedKeys: Set<String>,
        readElsewhereKeys: Set<String>,
    ): Planned? {
        val own = candidate.books.filter { it.source == candidate.source }
        val partner = candidate.books.filter { it.source != candidate.source }
        // B6/K3.5: a partner volume whose position label equals a FINISHED
        // own volume's label is the already-read story - suppressed before
        // any ordering decision (labels only; an unlabelled side never
        // participates).
        val finishedOwnLabels = own
            .filter { bookKey(it) in finishedKeys }
            .mapNotNull { SeriesCrossMatcher.parsePosition(it.seriesPosition) }
            .toSet()
        val partnerKept = partner.filterNot { book ->
            val label = SeriesCrossMatcher.parsePosition(book.seriesPosition)
            label != null && label in finishedOwnLabels
        }
        fun unread(book: Book): Boolean =
            bookKey(book) !in finishedKeys && bookKey(book) !in readElsewhereKeys

        val eligible: List<Book> = when {
            partnerKept.isEmpty() && partner.isEmpty() -> candidate.books
            partnerKept.isEmpty() -> own
            own.any { it.seriesPosition != null } && partnerKept.any { it.seriesPosition != null } -> {
                // Both sides labelled: the MERGED listing is the evidenced
                // interleave - keep its order, minus the suppressed books
                // (F8.5 review round, major 1: the interleave must survive).
                candidate.books.filter { it.source == candidate.source || it in partnerKept }
            }
            else -> {
                // Provider-grouped merge: the own section's order is the only
                // evidenced one. When it is exhausted, K3.5's "offered per
                // provider" applies: the partner's next volume is offered
                // only when the listener is demonstrably progressing in that
                // provider (an earlier partner volume finished or read
                // elsewhere) - never a cold volume 1 (minor 9).
                val ownNext = own.firstOrNull { unread(it) }
                if (ownNext != null) {
                    listOf(ownNext)
                } else {
                    val progressing = partner.any { !unread(it) }
                    if (progressing) partnerKept.filter { unread(it) } else emptyList()
                }
            }
        }
        val next = eligible.firstOrNull { unread(it) } ?: return null
        return Planned(candidate.seriesId, candidate.seriesName, next)
    }
}
