// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity

@RunWith(AndroidJUnit4::class)
class PlaybackPositionDaoTest {

    private lateinit var database: ReadAloudDatabase

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun teardown() {
        database.close()
    }

    private fun position(bookId: String, chapterId: String = "c1", positionMs: Long = 60_000) =
        PlaybackPositionEntity(
            bookId = bookId,
            bookSource = "LIBRIVOX",
            chapterId = chapterId,
            positionMs = positionMs,
            updatedAt = System.currentTimeMillis(),
        )

    @Test
    fun saveAndGet() = runTest {
        database.playbackPositionDao().upsert(position("book1"))
        val loaded = database.playbackPositionDao().get("book1", "LIBRIVOX")
        assertEquals(60_000L, loaded?.positionMs)
        assertEquals("c1", loaded?.chapterId)
    }

    @Test
    fun upsertOverwrites() = runTest {
        val dao = database.playbackPositionDao()
        dao.upsert(position("book1", positionMs = 10))
        dao.upsert(position("book1", chapterId = "c2", positionMs = 99))
        val loaded = dao.get("book1", "LIBRIVOX")
        assertEquals(99L, loaded?.positionMs)
        assertEquals("c2", loaded?.chapterId)
    }

    @Test
    fun getReturnsNullForUnknownBook() = runTest {
        assertNull(database.playbackPositionDao().get("nope", "LIBRIVOX"))
    }

    @Test
    fun deleteRemovesPosition() = runTest {
        val dao = database.playbackPositionDao()
        dao.upsert(position("book1"))
        dao.delete("book1", "LIBRIVOX")
        assertNull(dao.get("book1", "LIBRIVOX"))
    }

    @Test
    fun positionsAreScopedPerSource() = runTest {
        val dao = database.playbackPositionDao()
        dao.upsert(position("42").copy(bookSource = "LIBRIVOX", positionMs = 1))
        dao.upsert(position("42").copy(bookSource = "AKNINGA", positionMs = 2))
        assertEquals(1L, dao.get("42", "LIBRIVOX")?.positionMs)
        assertEquals(2L, dao.get("42", "AKNINGA")?.positionMs)
    }
}