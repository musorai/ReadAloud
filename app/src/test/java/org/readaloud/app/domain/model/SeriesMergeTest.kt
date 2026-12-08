package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Merged series listings (Knigavuhe provider design 4, K3): verified
 * workKey dedupe, label interleave when both sides carry labels, provider
 * sections otherwise, and never an invented order.
 */
class SeriesMergeTest {

    private fun book(
        id: String,
        source: BookSource,
        position: String? = null,
        workKey: String? = null,
    ) = Book(
        id = id,
        source = source,
        title = "Book $id",
        author = "A",
        seriesPosition = position,
        workKey = workKey,
    )

    @Test
    fun verifiedSameWorkAppearsOnceFollowedSourceWins() {
        val own = book("kv1", BookSource.KNIGAVUHE, "1.", workKey = "OL1W")
        val partner = book("ak1", BookSource.AKNINGA, workKey = "OL1W")
        val merged = SeriesMerge.merge(listOf(own), listOf(partner))
        assertEquals(listOf("kv1"), merged.map { it.id })
    }

    @Test
    fun unverifiedMatchesStaySeparate() {
        // Title-level similarity is never work linkage (design 4).
        val own = book("kv1", BookSource.KNIGAVUHE, "1.")
        val partner = book("ak1", BookSource.AKNINGA)
        val merged = SeriesMerge.merge(listOf(own), listOf(partner))
        assertEquals(listOf("kv1", "ak1"), merged.map { it.id })
    }

    @Test
    fun bothLabelledInterleavesByPosition() {
        val own = listOf(
            book("a1", BookSource.KNIGAVUHE, "1."),
            book("a3", BookSource.KNIGAVUHE, "3."),
        )
        val partner = listOf(
            book("b2", BookSource.AKNINGA, "2."),
            book("b25", BookSource.AKNINGA, "2.5"),
        )
        val merged = SeriesMerge.merge(own, partner)
        assertEquals(listOf("a1", "b2", "b25", "a3"), merged.map { it.id })
    }

    @Test
    fun unlabelledSideGroupsByProvider() {
        // The akniga listing carries no position labels (verified): the merge
        // groups by provider instead of guessing a global order.
        val own = listOf(
            book("a1", BookSource.KNIGAVUHE, "1."),
            book("a2", BookSource.KNIGAVUHE, "2."),
        )
        val partner = listOf(book("b1", BookSource.AKNINGA))
        val merged = SeriesMerge.merge(own, partner)
        assertEquals(listOf("a1", "a2", "b1"), merged.map { it.id })
    }

    /**
     * M46: the interleave requires BOTH sides to carry labels. With an
     * unlabelled own side and a labelled partner, the old `||` rule sorted
     * every own entry (null labels) to the END - the followed provider's
     * listing appeared after the partner's. Provider sections are the
     * honest order instead.
     */
    @Test
    fun unlabelledOwnSideWithALabelledPartnerGroupsByProvider() {
        val own = listOf(
            book("ak1", BookSource.AKNINGA),
            book("ak2", BookSource.AKNINGA),
        )
        val partner = listOf(
            book("kv1", BookSource.KNIGAVUHE, "1."),
            book("kv2", BookSource.KNIGAVUHE, "2."),
        )
        val merged = SeriesMerge.merge(own, partner)
        assertEquals(listOf("ak1", "ak2", "kv1", "kv2"), merged.map { it.id })
    }

    @Test
    fun unknownLabelsSortLastWithinTheListing() {
        val own = listOf(
            book("a1", BookSource.KNIGAVUHE, "1."),
            book("a?", BookSource.KNIGAVUHE, null),
        )
        val partner = listOf(book("b1", BookSource.AKNINGA, "2."))
        val merged = SeriesMerge.merge(own, partner)
        // a? has no label: it sorts after the labelled entries, never invented.
        assertEquals(listOf("a1", "b1", "a?"), merged.map { it.id })
    }

    @Test
    fun emptyPartnerLeavesOwnIntact() {
        val own = listOf(book("a1", BookSource.KNIGAVUHE, "1."))
        assertEquals(listOf("a1"), SeriesMerge.merge(own, emptyList()).map { it.id })
    }

    /**
     * Review (M46 follow-up): HomeViewModel always merges, partner possibly
     * empty. An own-only LABELLED listing still sorts by its labels - the
     * provider section keeps its order, the empty partner adds none.
     */
    @Test
    fun ownOnlyLabelledListingSortsByLabel() {
        val own = listOf(
            book("a2", BookSource.KNIGAVUHE, "2."),
            book("a1", BookSource.KNIGAVUHE, "1."),
            book("a3", BookSource.KNIGAVUHE, "3."),
        )
        val merged = SeriesMerge.merge(own, emptyList())
        assertEquals(listOf("a1", "a2", "a3"), merged.map { it.id })
    }
}