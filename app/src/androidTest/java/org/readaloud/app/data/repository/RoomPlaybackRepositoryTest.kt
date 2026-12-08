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
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.PlaybackPosition

/**
 * Continue-listing removal design 4.1/4.2 at the repository level: the
 * save-path preservation invariant (the plan-review blocker), removal parks
 * the row with its position, trash queries, restore, permanent deletion, and
 * the filtered/unfiltered most-recent pair. In-memory Room; the repository
 * previously had only DAO-level tests.
 */
@RunWith(AndroidJUnit4::class)
class RoomPlaybackRepositoryTest {

    private lateinit var database: ReadAloudDatabase
    private lateinit var repository: RoomPlaybackRepository

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = RoomPlaybackRepository(
            database.playbackPositionDao(),
            database.bookDao(),
            database.chapterDao(),
        )
        // A book + one chapter so the continue-item join computes progress.
        kotlinx.coroutines.runBlocking {
            database.bookDao().cacheMetadata(
                BookEntity(
                    id = "b1",
                    source = "LIBRIVOX",
                    title = "Book One",
                    author = "Author A",
                    genre = null,
                    description = null,
                    coverUrl = null,
                    durationMs = 100_000,
                ),
            )
            database.chapterDao().cacheChapters(
                "b1",
                "LIBRIVOX",
                listOf(
                    ChapterEntity(
                        id = "c1",
                        bookId = "b1",
                        bookSource = "LIBRIVOX",
                        position = 1,
                        title = "Chapter One",
                        audioUrl = "https://example.test/c1.mp3",
                        durationMs = 100_000,
                    ),
                ),
            )
        }
    }

    @After
    fun teardown() {
        database.close()
    }

    private fun position(
        bookId: String = "b1",
        chapterId: String = "c1",
        positionMs: Long = 60_000,
        updatedAt: Long = System.currentTimeMillis(),
    ) = PlaybackPosition(
        bookId = bookId,
        bookSource = BookSource.LIBRIVOX,
        chapterId = chapterId,
        positionMs = positionMs,
        updatedAt = updatedAt,
    )

    @Test
    fun savePathPreservesTheRemovalMark() = runTest {
        // The blocker's test: remove, save (the periodic 5s path), assert the
        // book is STILL removed and the position moved.
        repository.savePosition(position())
        repository.removeFromContinue("b1", BookSource.LIBRIVOX)
        repository.savePosition(position(positionMs = 70_000, updatedAt = 999L))

        val stored = repository.getPosition("b1", BookSource.LIBRIVOX)
        assertNotNull(stored)
        assertNotNull("the removal mark survives the save", stored!!.removedAt)
        assertEquals(70_000L, stored.positionMs)
        assertEquals(999L, stored.updatedAt)
    }

    @Test
    fun freshInsertPathIsActive() = runTest {
        // A never-played book takes the INSERT OR IGNORE branch: active row.
        repository.savePosition(position())
        val stored = repository.getPosition("b1", BookSource.LIBRIVOX)
        assertNotNull(stored)
        assertNull(stored!!.removedAt)
    }

    @Test
    fun removalParksTheRowWithItsPosition() = runTest {
        repository.savePosition(position(positionMs = 42_000))
        repository.removeFromContinue("b1", BookSource.LIBRIVOX)

        val stored = repository.getPosition("b1", BookSource.LIBRIVOX)
        assertNotNull("the position row stays", stored)
        assertEquals(42_000L, stored!!.positionMs)
        assertNotNull(stored.removedAt)
    }

    @Test
    fun trashQueriesListRemovedBooks() = runTest {
        // A second book so the trash has two entries with distinct times.
        database.bookDao().cacheMetadata(
            BookEntity(
                id = "b2", source = "LIBRIVOX", title = "Book Two", author = "Author B",
                genre = null, description = null, coverUrl = null, durationMs = 50_000,
            ),
        )
        database.chapterDao().cacheChapters(
            "b2",
            "LIBRIVOX",
            listOf(
                ChapterEntity(
                    id = "c2", bookId = "b2", bookSource = "LIBRIVOX", position = 1,
                    title = "Chapter", audioUrl = "https://example.test/c2.mp3", durationMs = 50_000,
                ),
            ),
        )
        repository.savePosition(position(updatedAt = 100L))
        repository.savePosition(position(bookId = "b2", chapterId = "c2", updatedAt = 200L))
        // Distinct removal timestamps via the DAO directly: removeFromContinue
        // stamps System.currentTimeMillis(), and runTest's delay is virtual
        // time - two calls could land in the same real millisecond and the
        // ORDER BY removed_at DESC tie would make the order assertion flaky.
        database.playbackPositionDao().markRemoved("b1", BookSource.LIBRIVOX.name, 1000L)
        database.playbackPositionDao().markRemoved("b2", BookSource.LIBRIVOX.name, 2000L)

        val trashed = repository.observeTrashed().first { it.size == 2 }
        assertEquals(2, trashed.size)
        // Most recently removed first.
        assertEquals("b2", trashed[0].bookId)
        assertEquals(2000L, trashed[0].removedAt)

        val trashedItems = repository.observeTrashedContinue().first { it.size == 2 }
        // The SAME join as the continue list: titles and live progress.
        assertEquals(setOf("Book One", "Book Two"), trashedItems.map { it.book.title }.toSet())
        assertTrue(trashedItems.all { it.progressFraction != null })
    }

    @Test
    fun restoreClearsTheMark() = runTest {
        repository.savePosition(position())
        repository.removeFromContinue("b1", BookSource.LIBRIVOX)
        repository.restoreFromContinue("b1", BookSource.LIBRIVOX)

        val stored = repository.getPosition("b1", BookSource.LIBRIVOX)
        assertNull(stored!!.removedAt)
        val trashed = repository.observeTrashed().first()
        assertTrue(trashed.isEmpty())
    }

    @Test
    fun permanentDeleteErasesTheRow() = runTest {
        repository.savePosition(position())
        repository.removeFromContinue("b1", BookSource.LIBRIVOX)
        repository.permanentlyDelete("b1", BookSource.LIBRIVOX)

        assertNull(repository.getPosition("b1", BookSource.LIBRIVOX))
        // A later save re-inserts it as ACTIVE (the row is gone; the session
        // block in the trash is what prevents this during playback).
        repository.savePosition(position(positionMs = 10_000))
        val stored = repository.getPosition("b1", BookSource.LIBRIVOX)
        assertNotNull(stored)
        assertNull(stored!!.removedAt)
    }

    @Test
    fun mostRecentActiveSkipsRemovedWhileUnfilteredDoesNot() = runTest {
        repository.savePosition(position(positionMs = 10_000, updatedAt = 100L))
        repository.savePosition(position(bookId = "b2", updatedAt = 200L))
        repository.removeFromContinue("b2", BookSource.LIBRIVOX)

        // b2 is the most recent OVERALL but removed; b1 is the most recent ACTIVE.
        assertEquals("b2", repository.getMostRecentPosition()?.bookId)
        assertEquals("b1", repository.getMostRecentActivePosition()?.bookId)
    }

    @Test
    fun observationsIncludeRemovedBooks() = runTest {
        // Design 4.2 contract: the observations stay unfiltered; the list
        // surfaces filter. A removed book is still IN the observations.
        repository.savePosition(position())
        repository.removeFromContinue("b1", BookSource.LIBRIVOX)

        val all = repository.observeAllPositions().first { it.isNotEmpty() }
        assertEquals(1, all.size)
        assertNotNull(all[0].removedAt)

        val continueItems = repository.observeContinueListening().first { it.isNotEmpty() }
        assertEquals(1, continueItems.size)
        assertNotNull(continueItems[0].position.removedAt)
    }
}