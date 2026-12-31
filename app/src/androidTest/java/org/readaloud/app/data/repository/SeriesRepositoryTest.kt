// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SeriesBookEntry
import org.readaloud.app.domain.model.TrackedSeries

/**
 * Task 13.1 acceptance: membership order, fractional/unknown positions,
 * multi-series membership, and no invented completeness, against in-memory
 * Room.
 */
@RunWith(AndroidJUnit4::class)
class SeriesRepositoryTest {

    private lateinit var database: ReadAloudDatabase
    private lateinit var repository: RoomSeriesRepository

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = RoomSeriesRepository(database.seriesDao(), database.workStateDao())
    }

    @After
    fun teardown() {
        database.close()
    }

    private fun series(id: String, source: BookSource = BookSource.ABS_SERVER, name: String = "Series $id") =
        TrackedSeries(id = TrackedSeries.idFor(source, id), source = source, externalId = id, name = name, updatedAt = 1L)

    private fun entry(seriesId: String, bookId: String, position: String?, order: Int) =
        SeriesBookEntry(seriesId = seriesId, bookId = bookId, bookSource = BookSource.ABS_SERVER, position = position, orderIndex = order)

    @Test
    fun membershipOrderFollowsTheProviderList() = runTest {
        val sid = series("s1").id
        repository.upsertSeries(series("s1"))
        // Delivered in provider order even when the list arrives unsorted by id.
        repository.replaceBooks(
            sid,
            listOf(entry(sid, "b3", "3", 0), entry(sid, "b1", "1", 1), entry(sid, "b2", "2", 2)),
        )
        val books = repository.observeBooks(sid).first { it.size == 3 }
        assertEquals(listOf("b3", "b1", "b2"), books.map { it.bookId })
    }

    @Test
    fun fractionalAndUnknownPositionsStayVerbatim() = runTest {
        val sid = series("s2").id
        repository.replaceBooks(
            sid,
            listOf(
                entry(sid, "b1", "1.5", 0),
                entry(sid, "b2", null, 1),
            ),
        )
        val books = repository.observeBooks(sid).first { it.size == 2 }
        assertEquals(listOf("1.5", null), books.map { it.position })
    }

    @Test
    fun sameBookInTwoSeriesIsTrackedTwice() = runTest {
        val s1 = series("s1").id
        val s2 = series("s2").id
        repository.replaceBooks(s1, listOf(entry(s1, "shared", "1", 0)))
        repository.replaceBooks(s2, listOf(entry(s2, "shared", "1", 0)))
        assertEquals("1", repository.bookEntry(s1, "shared", "ABS_SERVER")?.position)
        assertEquals("1", repository.bookEntry(s2, "shared", "ABS_SERVER")?.position)
    }

    @Test
    fun replaceBooksSwapsTheOldMembership() = runTest {
        val sid = series("s3").id
        repository.replaceBooks(sid, listOf(entry(sid, "old", null, 0)))
        repository.replaceBooks(sid, listOf(entry(sid, "new", "1", 0)))
        val books = repository.observeBooks(sid).first { it.size == 1 }
        assertEquals("new", books[0].bookId)
        assertNull(repository.bookEntry(sid, "old", "ABS_SERVER"))
    }

    @Test
    fun sameExternalIdOnDifferentSourcesStaysDistinct() = runTest {
        repository.upsertSeries(series("dup", BookSource.ABS_SERVER))
        repository.upsertSeries(series("dup", BookSource.LIBRIVOX))
        val all = repository.observeSeries().first { it.size == 2 }
        assertEquals(setOf(BookSource.ABS_SERVER, BookSource.LIBRIVOX), all.map { it.source }.toSet())
    }

    @Test
    fun deleteSeriesRemovesMembershipToo() = runTest {
        val sid = series("s4").id
        repository.replaceBooks(sid, listOf(entry(sid, "b1", null, 0)))
        repository.deleteSeries(sid)
        val books = repository.observeBooks(sid).first { it.isEmpty() }
        assertTrue(books.isEmpty())
        assertNull(repository.get(sid))
    }

    @Test
    fun workStateIsReversibleWithoutProgress() = runTest {
        repository.setWorkRead("work-1", read = true)
        val state = repository.getWorkState("work-1")
        assertTrue(state?.readElsewhere == true)
        repository.setWorkRead("work-1", read = false)
        assertEquals(false, repository.getWorkState("work-1")?.readElsewhere)
        assertEquals(false, repository.observeWorkStates().first().single().readElsewhere)
    }
}