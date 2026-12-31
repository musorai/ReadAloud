// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.PlaybackPosition

/**
 * The test-graph fake models the R0/R1 production semantics (plan R1 task 3):
 * an E2E asserting against this fake must be asserting the invariant, not the
 * fake's naivety.
 */
@RunWith(AndroidJUnit4::class)
class FakePlaybackRepositoryBehaviorTest {

    private fun repo() = FakePlaybackRepository().also { it.resetAll() }

    private fun position(
        bookId: String = "b1",
        positionMs: Long = 1000,
        updatedAt: Long = 100,
    ) = PlaybackPosition(bookId, BookSource.LIBRIVOX, "$bookId-ch1", positionMs, updatedAt)

    @Test
    fun saveAfterRemoveKeepsTheMark() = runBlocking {
        val repo = repo()
        repo.seedPosition(position())
        repo.removeFromContinue("b1", BookSource.LIBRIVOX)
        // The service's periodic save: position fields move, the mark stays.
        repo.savePosition(position(positionMs = 5000, updatedAt = 200))

        val stored = repo.getPosition("b1", BookSource.LIBRIVOX)
        assertNotNull(stored)
        assertNotNull("the save preserves the removal mark", stored!!.removedAt)
        assertEquals(5000L, stored.positionMs)
        assertEquals(200L, stored.updatedAt)
    }

    @Test
    fun freshSaveAfterPermanentDeleteIsActive() = runBlocking {
        val repo = repo()
        repo.seedPosition(position())
        repo.removeFromContinue("b1", BookSource.LIBRIVOX)
        repo.permanentlyDelete("b1", BookSource.LIBRIVOX)
        repo.savePosition(position(positionMs = 5000, updatedAt = 200))

        val stored = repo.getPosition("b1", BookSource.LIBRIVOX)
        assertNotNull(stored)
        assertNull("the re-inserted row is active", stored!!.removedAt)
    }

    @Test
    fun restoreClearsTheMarkAndRecordsTheCall() = runBlocking {
        val repo = repo()
        repo.seedPosition(position())
        repo.removeFromContinue("b1", BookSource.LIBRIVOX)
        repo.restoreFromContinue("b1", BookSource.LIBRIVOX)

        assertNull(repo.getPosition("b1", BookSource.LIBRIVOX)?.removedAt)
        assertEquals(listOf("LIBRIVOX:b1"), repo.restoreCalls)
    }

    @Test
    fun includeFinishedIsHonoured() = runBlocking {
        val repo = repo()
        val finished = ContinueItem(
            book = Book(id = "b2", source = BookSource.LIBRIVOX, title = "Two", author = "A"),
            position = position(bookId = "b2"),
            chapterIndex = 0, chapterCount = 1, progressFraction = 1f, isFinished = true,
        )
        val active = ContinueItem(
            book = Book(id = "b1", source = BookSource.LIBRIVOX, title = "One", author = "A"),
            position = position(),
            chapterIndex = 0, chapterCount = 1, progressFraction = 0.5f, isFinished = false,
        )
        repo.continueItems.value = listOf(finished, active)

        val default = repo.observeContinueListening().first()
        assertEquals(listOf("b1"), default.map { it.book.id })
        val all = repo.observeContinueListening(includeFinished = true).first()
        assertEquals(setOf("b1", "b2"), all.map { it.book.id }.toSet())
        assertTrue(default.isNotEmpty())
    }
}