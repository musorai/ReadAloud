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
    fun remainingTimeUsesTheSavedOffsetAndOnlyKnownChapterLengths() = runTest {
        repository.savePosition(position())
        val first = ChapterEntity(
            id = "c1", bookId = "b1", bookSource = "LIBRIVOX", position = 1, title = "One",
            audioUrl = "https://example.test/c1.mp3", durationMs = 100_000,
        )
        suspend fun remaining(secondDuration: Long?): Long? {
            val second = first.copy(id = "c2", position = 2, durationMs = secondDuration)
            database.chapterDao().cacheChapters("b1", "LIBRIVOX", listOf(first, second))
            return repository.observeContinueListening(false).first().single().remainingMs
        }
        assertEquals(85_000L, remaining(45_000L))
        assertNull(remaining(null))
    }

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

    // --- The M18 JOIN query (F2.8): one implementation of the continue and
    // --- trash lists, with the Phase 8 finished rule. ---

    /** A second book with two chapters (the last-chapter logic needs >= 2). */
    private suspend fun seedTwoChapterBook(
        lastChapterDurationMs: Long?,
        bookDurationMs: Long? = 400_000L,
    ) {
        database.bookDao().cacheMetadata(
            BookEntity(
                id = "b3",
                source = "LIBRIVOX",
                title = "Book Three",
                author = "Author C",
                genre = null,
                description = null,
                coverUrl = null,
                durationMs = bookDurationMs,
            ),
        )
        database.chapterDao().cacheChapters(
            "b3",
            "LIBRIVOX",
            listOf(
                ChapterEntity(
                    id = "b3-c1", bookId = "b3", bookSource = "LIBRIVOX", position = 1,
                    title = "Chapter One", audioUrl = "https://example.test/b3c1.mp3", durationMs = 200_000,
                ),
                ChapterEntity(
                    id = "b3-c2", bookId = "b3", bookSource = "LIBRIVOX", position = 2,
                    title = "Chapter Two", audioUrl = "https://example.test/b3c2.mp3",
                    durationMs = lastChapterDurationMs,
                ),
            ),
        )
    }

    @Test
    fun positionWithinThirtySecondsOfLastChapterEndIsFinished() = runTest {
        seedTwoChapterBook(lastChapterDurationMs = 200_000)
        // In the LAST chapter, 20s from its end (inside the 30s window).
        repository.savePosition(position(bookId = "b3", chapterId = "b3-c2", positionMs = 180_000))

        // b1 has no position in this test, so the default list is empty: the
        // finished b3 is excluded from it by the finished rule itself.
        val default = repository.observeContinueListening().first()
        assertTrue(
            "a book 20s from the end must count as finished",
            default.none { it.book.id == "b3" },
        )
        val withFinished = repository.observeContinueListening(includeFinished = true)
            .first { items -> items.any { it.book.id == "b3" } }
        assertTrue(withFinished.first { it.book.id == "b3" }.isFinished)
    }

    @Test
    fun finishedRuleFallsBackToBookDuration() = runTest {
        // The last chapter's duration is unknown: the book's total duration
        // is the fallback end marker.
        seedTwoChapterBook(lastChapterDurationMs = null, bookDurationMs = 400_000)
        repository.savePosition(position(bookId = "b3", chapterId = "b3-c2", positionMs = 390_000))

        val withFinished = repository.observeContinueListening(includeFinished = true).first()
        assertTrue(withFinished.any { it.book.id == "b3" && it.isFinished })
        val default = repository.observeContinueListening().first()
        assertTrue(default.none { it.book.id == "b3" })
    }

    @Test
    fun unknownDurationsCountAsUnfinished() = runTest {
        seedTwoChapterBook(lastChapterDurationMs = null, bookDurationMs = null)
        repository.savePosition(position(bookId = "b3", chapterId = "b3-c2", positionMs = 199_000))

        val withFinished = repository.observeContinueListening(includeFinished = true).first()
        assertTrue(withFinished.any { it.book.id == "b3" })
        assertTrue(withFinished.first { it.book.id == "b3" }.let { !it.isFinished })
    }

    @Test
    fun midBookPositionIsNeverFinished() = runTest {
        seedTwoChapterBook(lastChapterDurationMs = 200_000)
        // FIRST chapter, near its end: not the last chapter, never finished.
        repository.savePosition(position(bookId = "b3", chapterId = "b3-c1", positionMs = 199_000))

        val withFinished = repository.observeContinueListening(includeFinished = true).first()
        assertTrue(withFinished.first { it.book.id == "b3" }.let { !it.isFinished })
    }

    @Test
    fun removedFinishedBookStaysFinishedForSuppression() = runTest {
        // A16 / design 4.2: a removed FINISHED book stays finished - the
        // recommendation suppression keeps seeing it (else it would be
        // re-recommended), while the default list hides it as finished.
        seedTwoChapterBook(lastChapterDurationMs = 200_000)
        repository.savePosition(position(bookId = "b3", chapterId = "b3-c2", positionMs = 195_000))
        repository.removeFromContinue("b3", BookSource.LIBRIVOX)

        val withFinished = repository.observeContinueListening(includeFinished = true)
            .first { items -> items.any { it.book.id == "b3" } }
        assertTrue(withFinished.first { it.book.id == "b3" }.isFinished)
        assertNotNull(withFinished.first { it.book.id == "b3" }.position.removedAt)
    }

    @Test
    fun staleDownloadedRowsDoNotBreakTheFinishedRule() = runTest {
        // F2 review findings 5/6: the re-cache keeps stale DOWNLOADED rows
        // (a425704) and MARKS them (is_stale). The JOIN aggregates count only
        // VISIBLE rows, so a stale duplicate at position 2 AND a stale row at
        // a beyond-listing position (a shrunk listing) must both leave the
        // finished rule intact.
        seedTwoChapterBook(lastChapterDurationMs = 200_000)
        database.chapterDao().insertOrIgnore(
            ChapterEntity(
                id = "b3-stale-c2",
                bookId = "b3",
                bookSource = "LIBRIVOX",
                position = 2,
                title = "Old Chapter Two",
                audioUrl = "https://old.example.test/c2.mp3",
                durationMs = 200_000,
                isDownloaded = true,
                localPath = "/old/path/c2.mp3",
                isStale = true,
            ),
        )
        database.chapterDao().insertOrIgnore(
            ChapterEntity(
                id = "b3-stale-c5",
                bookId = "b3",
                bookSource = "LIBRIVOX",
                position = 5,
                title = "Old Chapter Five",
                audioUrl = "https://old.example.test/c5.mp3",
                durationMs = 200_000,
                isDownloaded = true,
                localPath = "/old/path/c5.mp3",
                isStale = true,
            ),
        )
        // In the (fresh) LAST chapter, near its end.
        repository.savePosition(position(bookId = "b3", chapterId = "b3-c2", positionMs = 195_000))

        val withFinished = repository.observeContinueListening(includeFinished = true)
            .first { items -> items.any { it.book.id == "b3" } }
        assertTrue(
            "stale rows must not stop the last chapter from matching",
            withFinished.first { it.book.id == "b3" }.isFinished,
        )
    }

    @Test
    fun missingBookRowDropsOutOfTheLists() = runTest {
        // A position whose book row is gone (cache cleared) leaves the JOIN -
        // the same shape the previous repository-level join produced.
        repository.savePosition(position(updatedAt = 100L))
        repository.savePosition(position(bookId = "ghost", chapterId = "ghost-c1", updatedAt = 200L))

        val items = repository.observeContinueListening().first { it.isNotEmpty() }
        assertEquals(listOf("b1"), items.map { it.book.id })
        val trashed = repository.observeTrashedContinue().first()
        assertTrue(trashed.none { it.book.id == "ghost" })
    }
}