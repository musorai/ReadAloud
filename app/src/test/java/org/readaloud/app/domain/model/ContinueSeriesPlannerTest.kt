// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueSeriesPlannerTest {

    private fun book(id: String, source: BookSource = BookSource.ABS_SERVER) =
        Book(id = id, source = source, title = "Book $id", author = "Author")

    private fun candidate(
        seriesId: String,
        name: String = "Series $seriesId",
        source: BookSource = BookSource.ABS_SERVER,
        books: List<Book>,
    ) = ContinueSeriesPlanner.Candidate(seriesId, name, source, books)

    private val li1 = book("li1")
    private val li2 = book("li2")
    private val li3 = book("li3")
    private val candidateS1 = candidate("ABS_SERVER:s1", books = listOf(li1, li2, li3))

    @Test
    fun firstUnfinishedInstalmentIsPlanned() {
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidateS1),
            finishedKeys = setOf("ABS_SERVER:li1"),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertEquals(1, planned.size)
        assertEquals("li2", planned[0].book.id)
        assertEquals("ABS_SERVER:s1", planned[0].seriesId)
    }

    @Test
    fun readElsewhereInstalmentsAreSkipped() {
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidateS1),
            finishedKeys = emptySet(),
            readElsewhereKeys = setOf("ABS_SERVER:li1", "ABS_SERVER:li2"),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertEquals("li3", planned.single().book.id)
    }

    @Test
    fun allKnownInstalmentsDoneYieldsNoRow() {
        // No invented completeness: a fully-worked series simply has no row.
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidateS1),
            finishedKeys = setOf("ABS_SERVER:li1", "ABS_SERVER:li2", "ABS_SERVER:li3"),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertTrue(planned.isEmpty())
    }

    @Test
    fun currentBookSuppressesItsSeriesOnly() {
        val other = candidate("ABS_SERVER:s2", books = listOf(book("x1")))
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidateS1, other),
            finishedKeys = emptySet(),
            readElsewhereKeys = emptySet(),
            currentBookKey = "ABS_SERVER:li2",
            skippedSeriesIds = emptySet(),
        )
        assertEquals(1, planned.size)
        assertEquals("ABS_SERVER:s2", planned[0].seriesId)
    }

    @Test
    fun skippedSeriesIsExcludedUntilUnskipped() {
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidateS1),
            finishedKeys = emptySet(),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = setOf("ABS_SERVER:s1"),
        )
        assertTrue(planned.isEmpty())
        // Undoing the skip restores the row (reversible by construction).
        val restored = ContinueSeriesPlanner.plan(
            listOf(candidateS1),
            finishedKeys = emptySet(),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertEquals("li1", restored.single().book.id)
    }

    @Test
    fun sameNameSeriesOnDifferentSourcesStayDistinct() {
        val abs = candidate("ABS_SERVER:s1", name = "Test Series", books = listOf(li1))
        val otherSource = candidate("LIBRIVOX:s1", name = "Test Series", source = BookSource.LIBRIVOX, books = listOf(book("lv1", BookSource.LIBRIVOX)))
        val planned = ContinueSeriesPlanner.plan(
            listOf(abs, otherSource),
            finishedKeys = emptySet(),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertEquals(2, planned.size)
        assertEquals(setOf("ABS_SERVER:s1", "LIBRIVOX:s1"), planned.map { it.seriesId }.toSet())
    }

    @Test
    fun partialSeriesKnowledgePlansOnlyFromKnownBooks() {
        // Known instalments 1 and 3 with 1 finished: the row points at 3;
        // the planner never claims what sits beyond the known list.
        val partial = candidate("ABS_SERVER:s3", books = listOf(li1, li3))
        val planned = ContinueSeriesPlanner.plan(
            listOf(partial),
            finishedKeys = setOf("ABS_SERVER:li1"),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertEquals("li3", planned.single().book.id)
    }

    @Test
    fun aBookIsPlannedAtMostOnceAcrossSeries() {
        // H20: the same instalment surfaced by two series listings (own +
        // merged partner, overlapping series) is planned once - under its
        // first eligible series - so the lane never shows it twice.
        val shared = book("shared")
        val s1 = candidate("ABS_SERVER:s1", name = "First", books = listOf(shared))
        val s2 = candidate("ABS_SERVER:s2", name = "Second", books = listOf(shared, book("s2b")))
        val planned = ContinueSeriesPlanner.plan(
            listOf(s1, s2),
            finishedKeys = emptySet(),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertEquals(1, planned.size)
        assertEquals("ABS_SERVER:s1", planned.single().seriesId)
        assertEquals("shared", planned.single().book.id)
    }

    @Test
    fun duplicateNextInstalmentCollapsesToOneRow() {
        // The partner merge can hand the planner the same book twice in one
        // candidate; the plan still yields a single row for it.
        val s1 = candidate("ABS_SERVER:s1", books = listOf(li1, li1))
        val planned = ContinueSeriesPlanner.plan(
            listOf(s1),
            finishedKeys = emptySet(),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertEquals("li1", planned.single().book.id)
    }

    // --- F8.5 (H25/B6, K3.5): cross-source planning rules ---

    private fun labelled(id: String, source: BookSource, position: String) =
        book(id, source).copy(seriesPosition = position)

    @Test
    fun aFinishedCurrentBookStillPlansTheSeries() {
        // F8.5: currentBookKey suppresses only while the book is UNFINISHED.
        // The listener finished li1 and is "on" it - the series still offers
        // its next instalment.
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidateS1),
            finishedKeys = setOf("ABS_SERVER:li1"),
            readElsewhereKeys = emptySet(),
            currentBookKey = "ABS_SERVER:li1",
            skippedSeriesIds = emptySet(),
        )
        assertEquals("li2", planned.single().book.id)
    }

    @Test
    fun anUnfinishedCurrentBookSuppressesItsSeries() {
        // The listener is inside li2 (unfinished): the series stays hidden.
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidateS1),
            finishedKeys = emptySet(),
            readElsewhereKeys = emptySet(),
            currentBookKey = "ABS_SERVER:li2",
            skippedSeriesIds = emptySet(),
        )
        assertTrue(planned.isEmpty())
    }

    @Test
    fun finishedEbookAndAudiobookPlanOneNextBookAcrossVerifiedSeries() {
        val first = labelled("kv1", BookSource.KNIGAVUHE, "1.").copy(workKey = "one", author = "Author Vale")
        val second = labelled("kv2", BookSource.KNIGAVUHE, "2.").copy(workKey = "two", author = "Author Vale")
        val partner = listOf(
            first.copy(id = "ak1", source = BookSource.AKNINGA),
            labelled("ak3", BookSource.AKNINGA, "3.").copy(author = "Author Vale"),
        )

        // Independently discovered listings, such as a playback-derived and
        // a separately opened provider listing, do not require a follow.
        val planned = ContinueSeriesPlanner.plan(
            listOf(
                candidate("kv", name = "Химеролог", source = BookSource.KNIGAVUHE, books = listOf(first, second)),
                candidate("ak", name = "Химеролог", source = BookSource.AKNINGA, books = partner),
            ),
            finishedKeys = setOf("KNIGAVUHE:kv2"),
            finishedWorkKeys = setOf("one"),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertEquals("ak3", planned.single().book.id)
        assertEquals(null, planned.single().missingVolume)
    }

    @Test
    fun anUnlabelledPartnerGroupIsNeverGuessedAsTheNext() {
        // K3.5: the merge is provider-grouped (akniga is unlabelled), the own
        // section is exhausted - planning the partner's volume 1 would
        // surface a different narration of an already-read story. No guess.
        val own = listOf(
            labelled("kv1", BookSource.KNIGAVUHE, "1."),
            labelled("kv2", BookSource.KNIGAVUHE, "2."),
        )
        val partner = listOf(book("ak1", BookSource.AKNINGA)) // no position label
        val merged = SeriesMerge.merge(own, partner)
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidate("SERIES:KNIGAVUHE:kh", source = BookSource.KNIGAVUHE, books = merged)),
            finishedKeys = setOf("KNIGAVUHE:kv1", "KNIGAVUHE:kv2"),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertTrue("an ambiguous partner order is not guessed", planned.isEmpty())
    }

    @Test
    fun providerGroupedMergePlansFromTheOwnSectionFirst() {
        // Ambiguous ordering, but the OWN section still has an unfinished
        // instalment: the honest next comes from the own section, never from
        // the partner group.
        val own = listOf(
            labelled("kv1", BookSource.KNIGAVUHE, "1."),
            labelled("kv2", BookSource.KNIGAVUHE, "2."),
        )
        val partner = listOf(book("ak1", BookSource.AKNINGA))
        val merged = SeriesMerge.merge(own, partner)
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidate("SERIES:KNIGAVUHE:kh", source = BookSource.KNIGAVUHE, books = merged)),
            finishedKeys = setOf("KNIGAVUHE:kv1"),
            readElsewhereKeys = emptySet(),
            currentBookKey = null,
            skippedSeriesIds = emptySet(),
        )
        assertEquals("kv2", planned.single().book.id)
    }

    @Test
    fun anAlignedPartnerFillsAGapBeforeLaterVolumes() {
        val anchor = labelled("kv1", BookSource.KNIGAVUHE, "1.").copy(workKey = "one")
        val own = listOf(anchor, labelled("kv2", BookSource.KNIGAVUHE, "2."), labelled("kv4", BookSource.KNIGAVUHE, "4."))
        val partner = listOf(
            anchor.copy(id = "ak1", source = BookSource.AKNINGA),
            labelled("ak3", BookSource.AKNINGA, "3."),
        )
        val merged = SeriesMerge.merge(own, partner)
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidate("kv", source = BookSource.KNIGAVUHE, books = merged).copy(recordings = own + partner)),
            setOf("KNIGAVUHE:kv1", "KNIGAVUHE:kv2"), emptySet(), null, emptySet(),
        )
        assertEquals("ak3", planned.single().book.id)
        assertEquals(null, planned.single().missingVolume)
    }

    @Test
    fun aPartnerInProgressOffersItsNextVolume() {
        // F8.5 review round (minor 9): own exhausted, but the listener is
        // demonstrably progressing in the partner's provider (ak1 read
        // elsewhere) - the partner's next volume is offered; a cold partner
        // (nothing read) still gets no guess.
        val own = listOf(
            labelled("kv1", BookSource.KNIGAVUHE, "1."),
            labelled("kv2", BookSource.KNIGAVUHE, "2."),
        )
        val partner = listOf(
            book("ak1", BookSource.AKNINGA),
            book("ak2", BookSource.AKNINGA),
        )
        val merged = SeriesMerge.merge(own, partner) // provider-grouped
        val inputs: (Set<String>) -> List<ContinueSeriesPlanner.Planned> = { readElsewhere ->
            ContinueSeriesPlanner.plan(
                listOf(candidate("SERIES:KNIGAVUHE:kh", source = BookSource.KNIGAVUHE, books = merged)),
                finishedKeys = setOf("KNIGAVUHE:kv1", "KNIGAVUHE:kv2"),
                readElsewhereKeys = readElsewhere,
                currentBookKey = null,
                skippedSeriesIds = emptySet(),
            )
        }
        // Progressing in the partner provider: the next partner volume is offered.
        assertEquals("ak2", inputs(setOf("AKNINGA:ak1")).single().book.id)
        // No progress there: still no guess.
        assertTrue(inputs(emptySet()).isEmpty())
    }

    @Test
    fun aKnownGapRoutesTheNextCardToTheMissingVolume() {
        val first = labelled("one", BookSource.ABS_SERVER, "1")
        val later = labelled("three", BookSource.ABS_SERVER, "3")
        val series = candidate("SERIES:ABS_SERVER:one", books = listOf(first, later))
        val plan = ContinueSeriesPlanner.plan(
            listOf(series), setOf("ABS_SERVER:one"), emptySet(), null, emptySet(),
        ).single()
        assertEquals("three", plan.book.id)
        assertEquals(2, plan.missingVolume)
    }

    @Test
    fun aDifferentWorkAtTheSamePositionCannotSupplyTheNextBook() {
        val own = listOf(labelled("kv1", BookSource.KNIGAVUHE, "1."), labelled("kv2", BookSource.KNIGAVUHE, "2."))
        val partner = listOf(labelled("ak2", BookSource.AKNINGA, "2."))
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidate("kv", source = BookSource.KNIGAVUHE, books = SeriesMerge.merge(own, partner))),
            setOf("KNIGAVUHE:kv1", "KNIGAVUHE:kv2"), emptySet(), null, emptySet(),
        )
        assertTrue(planned.isEmpty())
    }

    @Test
    fun unclassifiedFractionDoesNotDisplaceAKnownMainVolume() {
        val books = listOf(labelled("one", BookSource.ABS_SERVER, "1"),
            labelled("extra", BookSource.ABS_SERVER, "1.5"), labelled("two", BookSource.ABS_SERVER, "2"))
        val planned = ContinueSeriesPlanner.plan(
            listOf(candidate("series", books = books)), setOf("ABS_SERVER:one"), emptySet(), null, emptySet(),
        )
        assertEquals("two", planned.single().book.id)
    }

    @Test
    fun finishedPartnerRecordingCompletesOnlyTheVerifiedWorkAfterMerge() {
        val first = labelled("owned-one", BookSource.KNIGAVUHE, "1").copy(workKey = "/works/OL123W")
        val finishedPartner = labelled("partner-one", BookSource.AKNINGA, "0.1").copy(workKey = first.workKey)
        val other = labelled("owned-two", BookSource.KNIGAVUHE, "2").copy(workKey = "/works/OL456W")
        val merged = SeriesMerge.merge(listOf(first, other), listOf(finishedPartner))
        val tracked = candidate("series", source = BookSource.KNIGAVUHE, books = merged)
            .copy(recordings = listOf(first, other, finishedPartner))
        val picks = ContinueSeriesPlanner.plan(
            listOf(tracked), setOf("AKNINGA:partner-one"), emptySet(), null, emptySet(),
        )
        assertEquals("owned-two", picks.single().book.id)
    }
}