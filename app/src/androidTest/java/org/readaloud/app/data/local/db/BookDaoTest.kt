// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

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
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.entity.BookEntity

/**
 * The F1.1 re-cache contract (review remediation plan, finding C1): re-caching
 * keeps bookmark, pin, last-played, work key and first-seen; metadata refreshes;
 * a targeted setWorkKey writes only the work key; explicit delete still works.
 */
@RunWith(AndroidJUnit4::class)
class BookDaoTest {

    private lateinit var database: ReadAloudDatabase
    private lateinit var bookDao: BookDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
        bookDao = database.bookDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    private fun book(
        id: String,
        source: String = "LIBRIVOX",
        title: String = "Book $id",
    ) = BookEntity(
        id = id,
        source = source,
        title = title,
        author = "Author",
        genre = null,
        description = null,
        coverUrl = null,
        durationMs = null,
    )

    @Test
    fun cacheMetadataInsertsAndGetById() = runTest {
        bookDao.cacheMetadata(book("123"))
        val loaded = bookDao.getById("123", "LIBRIVOX")
        assertEquals("Book 123", loaded?.title)
        assertNull(bookDao.getById("999", "LIBRIVOX"))
    }

    @Test
    fun reCacheKeepsUserOwnedFields() = runTest {
        // The C1 regression: a fresh metadata payload carries none of the
        // user-owned fields; the stored row must keep them all.
        bookDao.cacheMetadata(
            book("1").copy(
                isBookmarked = true,
                isPinned = true,
                lastPlayedAt = 555L,
                workKey = "/works/OL1W",
                firstSeenAt = 111L,
                cachedAt = 1L,
            ),
        )
        bookDao.cacheMetadata(
            book("1").copy(
                title = "Book 1 (revised)",
                author = "New Author",
                cachedAt = 2L,
                // incoming nulls for everything user-owned
                workKey = null,
                firstSeenAt = 999L,
            ),
        )
        val reloaded = bookDao.getById("1", "LIBRIVOX")!!
        assertEquals("Book 1 (revised)", reloaded.title)
        assertEquals("New Author", reloaded.author)
        assertTrue("bookmark survives the re-cache", reloaded.isBookmarked)
        assertTrue("pin survives the re-cache", reloaded.isPinned)
        assertEquals("last-played survives the re-cache", 555L, reloaded.lastPlayedAt)
        assertEquals("work key survives a null incoming value", "/works/OL1W", reloaded.workKey)
        assertEquals("first-seen is never refreshed", 111L, reloaded.firstSeenAt)
        assertEquals("cached_at is refreshed", 2L, reloaded.cachedAt)
    }

    @Test
    fun reCacheWritesWorkKeyAndFirstSeenWhenStillUnknown() = runTest {
        bookDao.cacheMetadata(book("1"))
        val fresh = bookDao.getById("1", "LIBRIVOX")!!
        assertNull(fresh.workKey)
        assertNull(fresh.firstSeenAt)
        // An incoming work key / first-seen lands when the row has none.
        bookDao.cacheMetadata(book("1").copy(workKey = "/works/OL2W", firstSeenAt = 42L))
        val loaded = bookDao.getById("1", "LIBRIVOX")!!
        assertEquals("/works/OL2W", loaded.workKey)
        assertEquals(42L, loaded.firstSeenAt)
    }

    @Test
    fun sameIdDifferentSourcesDoNotCollide() = runTest {
        bookDao.cacheMetadata(book("42", source = "LIBRIVOX", title = "English"))
        bookDao.cacheMetadata(book("42", source = "AKNINGA", title = "Russian"))
        assertEquals("English", bookDao.getById("42", "LIBRIVOX")?.title)
        assertEquals("Russian", bookDao.getById("42", "AKNINGA")?.title)
    }

    @Test
    fun insertOrIgnoreKeepsAnExistingRowUntouched() = runTest {
        bookDao.cacheMetadata(book("1").copy(title = "Original", isBookmarked = true))
        // A setBookmarked on a search result inserts the (unchanged) payload;
        // the stored row must not be rewritten by the IGNORE insert.
        bookDao.insertOrIgnore(book("1").copy(title = "Other"))
        val loaded = bookDao.getById("1", "LIBRIVOX")!!
        assertEquals("Original", loaded.title)
        assertTrue(loaded.isBookmarked)
    }

    @Test
    fun setWorkKeyWritesOnlyTheWorkKey() = runTest {
        bookDao.cacheMetadata(book("1").copy(title = "T", workKey = "/works/OLD"))
        bookDao.setWorkKey("1", "LIBRIVOX", "/works/NEW")
        val loaded = bookDao.getById("1", "LIBRIVOX")!!
        assertEquals("/works/NEW", loaded.workKey)
        assertEquals("T", loaded.title)
    }

    @Test
    fun bookmarkTogglePersists() = runTest {
        bookDao.insertOrIgnore(book("1"))
        bookDao.setBookmarked("1", "LIBRIVOX", true)
        assertTrue(bookDao.getById("1", "LIBRIVOX")!!.isBookmarked)
        bookDao.setBookmarked("1", "LIBRIVOX", false)
        assertEquals(false, bookDao.getById("1", "LIBRIVOX")!!.isBookmarked)
    }

    @Test
    fun bookmarksOrderedByLastPlayedDescending() = runTest {
        bookDao.cacheMetadata(book("1").copy(isBookmarked = true, lastPlayedAt = 100))
        bookDao.cacheMetadata(book("2").copy(isBookmarked = true, lastPlayedAt = 300))
        bookDao.cacheMetadata(book("3").copy(isBookmarked = true, lastPlayedAt = 200))
        val bookmarks = bookDao.observeBookmarks().first()
        assertEquals(listOf("2", "3", "1"), bookmarks.map { it.id })
    }

    @Test
    fun deleteRemovesBook() = runTest {
        bookDao.cacheMetadata(book("1"))
        bookDao.delete("1", "LIBRIVOX")
        assertNull(bookDao.getById("1", "LIBRIVOX"))
    }
}
