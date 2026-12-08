package org.readaloud.app.domain.model

/**
 * Merged series listings (Knigavuhe provider design 4): the followed
 * provider's books plus the verified partner's books, in one honest order.
 *
 * - A recording verified identical across providers (the enrichment EXACT
 *   workKey) appears once - the followed provider's copy wins. Uncertain
 *   matches (null workKey) stay separate: title alone is never work linkage.
 * - Ordering: when BOTH sides carry position labels, entries interleave by
 *   the parsed label (unknown labels sort last within the listing, never
 *   invented). Otherwise the listing is provider-grouped (followed source
 *   first, then the partner): an inconsistent label set never produces a
 *   guessed global order.
 */
object SeriesMerge {

    fun merge(own: List<Book>, partner: List<Book>): List<Book> {
        // Verified-identity dedupe: same non-null workKey -> one row.
        val ownWorkKeys = own.mapNotNull { it.workKey }.toSet()
        val partnerDeduped = partner.filterNot { book ->
            book.workKey != null && book.workKey in ownWorkKeys
        }
        val ownHasAnyLabel = own.any { it.seriesPosition != null }
        val partnerHasAnyLabel = partnerDeduped.any { it.seriesPosition != null }
        // M46: BOTH sides must carry labels before a global order is attempted.
        // A labelled partner next to an unlabelled own listing used to sort the
        // whole own side last (its null labels became MAX_VALUE), moving the
        // FOLLOWED provider's books behind the partner's - provider sections
        // are the honest order whenever one side cannot participate.
        return if (ownHasAnyLabel && partnerHasAnyLabel) {
            // Interleave: labelled entries sort by their position value;
            // unlabelled entries keep their relative order at the END (an
            // unknown position is never invented, design 4).
            (own + partnerDeduped).sortedWith(
                compareBy<Book> { SeriesCrossMatcher.parsePosition(it.seriesPosition) ?: Double.MAX_VALUE },
            )
        } else {
            // No interleave: one side has no labels (or neither does) - keep
            // provider-grouped sections, the followed source's order first.
            own + partnerDeduped
        }
    }
}