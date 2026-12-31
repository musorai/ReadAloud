// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Plans the Continue Your Series shelf (plan Task 13.4; review remediation
 * F8.5, H25/B5/B6): one eligible next instalment per active series. Pure and
 * provider-scoped; every rule is honest about what the data supports:
 *
 * - A verified shared order can fill gaps across providers. Distinct or
 *   conflicting provider orders stay separate.
 * - An unclassified fractional entry cannot replace a known main volume.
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

        val active = candidates.filter { it.seriesId !in skippedSeriesIds }
        return combineVerifiedSeries(active).asSequence()
            .filter { candidate ->
                currentBookKey == null || candidate.recordings.none { book ->
                    bookKey(book) == currentBookKey && !completed(book)
                }
            }
            .mapNotNull { candidate -> nextInstalment(candidate, ::completed) }
            .distinctBy { it.book.workKey?.takeIf(String::isNotBlank)?.let { key -> "work:$key" } ?: bookKey(it.book) }
            .toList()
    }

    private fun combineVerifiedSeries(candidates: List<Candidate>): List<Candidate> {
        val combined = mutableListOf<Candidate>()
        for (incoming in candidates) {
            val index = combined.indexOfFirst { current ->
                val primary = current.recordings.filter { it.source == current.source }
                current.source != incoming.source &&
                    incoming.recordings.all { it.source == incoming.source } &&
                    SeriesCrossMatcher.matches(
                        SeriesCrossMatcher.Listing(current.seriesName, primary.map(Book::author).distinct()),
                        SeriesCrossMatcher.Listing(incoming.seriesName, incoming.recordings.map(Book::author).distinct()),
                    ) &&
                    SeriesMerge.compatibleOrder(primary, incoming.recordings)
            }
            if (index < 0) {
                combined += incoming
                continue
            }
            val current = combined[index]
            val raw = (current.recordings + incoming.recordings).distinctBy(::bookKey)
            val (own, other) = raw.partition { it.source == current.source }
            if (other.groupBy(Book::source).values.all { SeriesMerge.compatibleOrder(own, it) } &&
                SeriesMerge.compatibleOrder(own, other)
            ) {
                combined[index] = current.copy(books = SeriesMerge.merge(own, other), recordings = raw)
            } else {
                combined += incoming
            }
        }
        return combined
    }

    private fun nextInstalment(candidate: Candidate, completed: (Book) -> Boolean): Planned? {
        val own = candidate.books.filter { it.source == candidate.source }
        val partner = candidate.books.filter { it.source != candidate.source }
        val ownRecordings = candidate.recordings.filter { it.source == candidate.source }
        val partnerRecordings = candidate.recordings.filter { it.source != candidate.source }
        val sharedOrder = partnerRecordings.isNotEmpty() &&
            SeriesMerge.compatibleOrder(ownRecordings, partnerRecordings)

        val order = when {
            partner.isEmpty() -> own
            sharedOrder -> candidate.books
            own.any { !completed(it) } -> own
            // Continue an independently established provider order only after
            // progress there. A conflicting numbered order stays separate.
            partnerRecordings.none { SeriesCrossMatcher.parsePosition(it.seriesPosition) != null } &&
                partner.any { completed(it) } -> partner
            else -> emptyList()
        }
        val main = order.filter { SeriesGaps.wholePosition(it.seriesPosition) != null }
        val eligible = main.ifEmpty {
            order.filter { SeriesCrossMatcher.parsePosition(it.seriesPosition) == null }
        }
        val next = eligible.firstOrNull { !completed(it) } ?: return null
        val position = SeriesGaps.wholePosition(next.seriesPosition)
        val gap = position?.let { volume ->
            SeriesGaps.missingVolumes(main.map { it.seriesPosition }).firstOrNull { it < volume }
        }
        return Planned(candidate.seriesId, candidate.seriesName, next, gap)
    }
}
