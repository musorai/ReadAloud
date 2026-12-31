// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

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
    fun verifiedSharedVolumeAlignsProviderPositions() {
        val own = listOf(
            book("a1", BookSource.KNIGAVUHE, "1.", workKey = "one"),
            book("a3", BookSource.KNIGAVUHE, "3."),
        )
        val partner = listOf(
            book("b1", BookSource.AKNINGA, "1", workKey = "one"),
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
        assertEquals(listOf("a1", "a?", "b1"), merged.map { it.id })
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

    /**
     * The section rule is "ANY label sorts the side" (the code and this
     * suite's wording agree): a PARTLY labelled section sorts its labelled
     * entries by label and sends the unlabelled ones to the end, in their
     * original order.
     */
    @Test
    fun partlyLabelledSectionSortsLabelledFirstUnlabelledLast() {
        val own = listOf(
            book("a-x", BookSource.KNIGAVUHE),
            book("a2", BookSource.KNIGAVUHE, "2."),
            book("a-y", BookSource.KNIGAVUHE),
            book("a1", BookSource.KNIGAVUHE, "1."),
        )
        val merged = SeriesMerge.merge(own, emptyList())
        assertEquals(listOf("a1", "a2", "a-x", "a-y"), merged.map { it.id })
    }

    /**
     * An out-of-order labelled own side next to an UNLABELLED partner side:
     * the own section is put in label order, the partner keeps its own order
     * behind it, and the sides never interleave (one side cannot
     * participate).
     */
    @Test
    fun labelledSideOutOfOrderNextToUnlabelledSideGroupsByProvider() {
        val own = listOf(
            book("a3", BookSource.KNIGAVUHE, "3."),
            book("a1", BookSource.KNIGAVUHE, "1."),
            book("a2", BookSource.KNIGAVUHE, "2."),
        )
        val partner = listOf(
            book("b2", BookSource.AKNINGA),
            book("b1", BookSource.AKNINGA),
        )
        val merged = SeriesMerge.merge(own, partner)
        assertEquals(listOf("a1", "a2", "a3", "b2", "b1"), merged.map { it.id })
    }

    @Test
    fun conflictingNumberingOrUnverifiedSameSlotKeepsTheProviderOrdersSeparate() {
        val own = listOf(
            book("a1", BookSource.KNIGAVUHE, "1", workKey = "one"),
            book("a3", BookSource.KNIGAVUHE, "3", workKey = "three"),
        )
        val shifted = listOf(
            book("b1", BookSource.AKNINGA, "2", workKey = "one"),
            book("b2", BookSource.AKNINGA, "3", workKey = "another"),
        )
        assertEquals(listOf("a1", "a3", "b2"), SeriesMerge.merge(own, shifted).map(Book::id))
        val sameNumber = listOf(shifted.first().copy(seriesPosition = "1"), shifted.last())
        assertEquals(listOf("a1", "a3", "b2"), SeriesMerge.merge(own, sameNumber).map(Book::id))
    }
}