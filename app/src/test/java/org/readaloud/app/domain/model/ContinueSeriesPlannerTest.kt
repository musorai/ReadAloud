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
}