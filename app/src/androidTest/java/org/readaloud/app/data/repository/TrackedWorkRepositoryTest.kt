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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.domain.model.TrackedWork

/**
 * U6 (unified catalogue design 5.4): RoomTrackedWorkRepository against
 * in-memory Room - track/untrack round trips, observation order, and the
 * recheck timestamp. Tracking stores the work identity only.
 */
@RunWith(AndroidJUnit4::class)
class TrackedWorkRepositoryTest {

    private lateinit var database: ReadAloudDatabase
    private lateinit var repository: RoomTrackedWorkRepository

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = RoomTrackedWorkRepository(database.trackedWorkDao())
    }

    @After
    fun teardown() {
        database.close()
    }

    private fun work(key: String = "OL1W", title: String = "Dune", trackedAt: Long = 1L) =
        TrackedWork(
            workKey = key,
            title = title,
            author = "Herbert",
            provider = "openlibrary",
            trackedAt = trackedAt,
        )

    @Test
    fun trackThenObserveRoundTripsTheWork() = runTest {
        repository.track(work())
        val observed = repository.observeAll().first { it.isNotEmpty() }
        assertEquals(1, observed.size)
        assertEquals("OL1W", observed[0].workKey)
        assertEquals("Dune", observed[0].title)
        assertEquals("Herbert", observed[0].author)
        assertEquals("openlibrary", observed[0].provider)
        assertNull(observed[0].lastCheckedAt)
    }

    @Test
    fun untrackRemovesTheWork() = runTest {
        repository.track(work())
        repository.untrack("OL1W")
        val observed = repository.observeAll().first { it.isEmpty() }
        assertTrue(observed.isEmpty())
        assertNull(repository.get("OL1W"))
    }

    @Test
    fun recordCheckSetsTheTimestamp() = runTest {
        repository.track(work())
        repository.recordCheck("OL1W", 42L)
        val loaded = repository.get("OL1W")
        assertNotNull(loaded)
        assertEquals(42L, loaded!!.lastCheckedAt)
    }

    @Test
    fun retrackingReplacesTheIdentity() = runTest {
        repository.track(work(title = "Old title"))
        repository.track(work(title = "New title", trackedAt = 2L))
        val observed = repository.observeAll().first { it.size == 1 }
        assertEquals("New title", observed[0].title)
        assertEquals(2L, observed[0].trackedAt)
    }

    @Test
    fun nextForRecheckPutsNeverAttemptedWorksFirst() = runTest {
        // F8.7/M43: NULL last_attempted_at sorts first on plain ASC (SQLite
        // 3.22 ships with minSdk 29; there is no NULLS LAST to reach for).
        repository.track(work(key = "OL1", trackedAt = 1L).copy(lastAttemptedAt = 100L))
        repository.track(work(key = "OL2", trackedAt = 2L))
        repository.track(work(key = "OL3", trackedAt = 3L).copy(lastAttemptedAt = 50L))

        val batch = repository.nextForRecheck(limit = 3)
        assertEquals(listOf("OL2", "OL3", "OL1"), batch.map { it.workKey })
    }

    @Test
    fun nextForRecheckRotatesAttemptedWorksToTheBack() = runTest {
        repository.track(work(key = "OL1", trackedAt = 1L))
        repository.track(work(key = "OL2", trackedAt = 2L))
        repository.track(work(key = "OL3", trackedAt = 3L))

        val first = repository.nextForRecheck(limit = 2)
        assertEquals(listOf("OL1", "OL2"), first.map { it.workKey })
        first.forEach { repository.recordAttempt(it.workKey, attemptedAt = 100L) }

        // The attempted works moved to the back; OL3 leads the next batch -
        // attempts alone drive the rotation, complete or not.
        val second = repository.nextForRecheck(limit = 3)
        assertEquals(listOf("OL3", "OL1", "OL2"), second.map { it.workKey })
    }

    @Test
    fun nextForRecheckBreaksAttemptTiesOnTheOldestTrack() = runTest {
        // F8.7 review round (minor 9): works attempted in the same millisecond
        // rotate in tracking order, never arbitrarily.
        repository.track(work(key = "OL-b", trackedAt = 2L))
        repository.track(work(key = "OL-a", trackedAt = 1L))
        repository.recordAttempt("OL-a", attemptedAt = 50L)
        repository.recordAttempt("OL-b", attemptedAt = 50L)
        repository.track(work(key = "OL-new", trackedAt = 3L))

        val batch = repository.nextForRecheck(limit = 3)
        assertEquals(listOf("OL-new", "OL-a", "OL-b"), batch.map { it.workKey })
    }

    @Test
    fun recordAttemptIsVisibleWithoutTouchingLastChecked() = runTest {
        repository.track(work())
        repository.recordAttempt("OL1W", attemptedAt = 42L)
        val loaded = repository.get("OL1W")!!
        assertEquals(42L, loaded.lastAttemptedAt)
        assertNull(loaded.lastCheckedAt)
    }

    @Test
    fun nextForRecheckIsLimited() = runTest {
        kotlinx.coroutines.runBlocking {
            repeat(5) { repository.track(work(key = "OL$it", trackedAt = it.toLong())) }
        }
        assertEquals(2, repository.nextForRecheck(limit = 2).size)
    }
}