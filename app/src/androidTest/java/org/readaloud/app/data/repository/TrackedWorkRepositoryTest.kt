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
}