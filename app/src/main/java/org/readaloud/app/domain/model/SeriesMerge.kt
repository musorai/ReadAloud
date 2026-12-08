package org.readaloud.app.domain.model

/**
 * Merged series listings (Knigavuhe provider design 4): the followed
 * provider's books plus the verified partner's books, in one honest order.
 *
 * - A recording verified identical across providers (the enrichment EXACT
 *   workKey) appears once - the followed provider's copy wins. Uncertain
 *   matches (null workKey) stay separate: title alone is never work linkage.
 * - Ordering: a side whose entries carry ANY position label is sorted by
 *   that label (entries without a label sort last within the side, never
 *   invented); a side with no labels at all keeps the provider's own order.
 *   When BOTH sides carry at least one label, the sides interleave by the
 *   parsed label. Otherwise the listing is provider-grouped (followed
 *   source first, then the partner): one side cannot participate, so no
 *   global order is guessed.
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
        val byPosition = compareBy<Book> {
            SeriesCrossMatcher.parsePosition(it.seriesPosition) ?: Double.MAX_VALUE
        }
        // A side carrying ANY label orders by its labels even on its own: an
        // own-only listing (the partner absent or empty - HomeViewModel always
        // merges) must not lose its label order, and a PARTLY labelled side
        // sorts its labelled entries first with the unlabelled ones last
        // (review, M46).
        val ownSection = if (ownHasAnyLabel) own.sortedWith(byPosition) else own
        val partnerSection =
            if (partnerHasAnyLabel) partnerDeduped.sortedWith(byPosition) else partnerDeduped
        return if (ownHasAnyLabel && partnerHasAnyLabel) {
            // Interleave: BOTH sides carry labels, so a global order by the
            // parsed position is honest (unlabelled entries sort last within
            // the listing, never invented, design 4).
            (ownSection + partnerSection).sortedWith(byPosition)
        } else {
            // Provider-grouped sections, the followed source's order first:
            // one side cannot participate, so no global order is guessed.
            ownSection + partnerSection
        }
    }
}