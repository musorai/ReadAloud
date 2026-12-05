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

    private fun book(id: String, source: String = "LIBRIVOX", title: String = "Book $id") = BookEntity(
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
    fun upsertAndGetById() = runTest {
        bookDao.upsert(book("123"))
        val loaded = bookDao.getById("123", "LIBRIVOX")
        assertEquals("Book 123", loaded?.title)
        assertNull(bookDao.getById("999", "LIBRIVOX"))
    }

    @Test
    fun sameIdDifferentSourcesDoNotCollide() = runTest {
        bookDao.upsert(book("42", source = "LIBRIVOX", title = "English"))
        bookDao.upsert(book("42", source = "AKNINGA", title = "Russian"))
        assertEquals("English", bookDao.getById("42", "LIBRIVOX")?.title)
        assertEquals("Russian", bookDao.getById("42", "AKNINGA")?.title)
    }

    @Test
    fun bookmarkTogglePersists() = runTest {
        bookDao.upsert(book("1"))
        bookDao.setBookmarked("1", "LIBRIVOX", true)
        assertTrue(bookDao.getById("1", "LIBRIVOX")!!.isBookmarked)
        bookDao.setBookmarked("1", "LIBRIVOX", false)
        assertEquals(false, bookDao.getById("1", "LIBRIVOX")!!.isBookmarked)
    }

    @Test
    fun bookmarksOrderedByLastPlayedDescending() = runTest {
        bookDao.upsert(book("1").copy(isBookmarked = true, lastPlayedAt = 100))
        bookDao.upsert(book("2").copy(isBookmarked = true, lastPlayedAt = 300))
        bookDao.upsert(book("3").copy(isBookmarked = true, lastPlayedAt = 200))
        val bookmarks = bookDao.observeBookmarks().first()
        assertEquals(listOf("2", "3", "1"), bookmarks.map { it.id })
    }

    @Test
    fun deleteRemovesBook() = runTest {
        bookDao.upsert(book("1"))
        bookDao.delete("1", "LIBRIVOX")
        assertNull(bookDao.getById("1", "LIBRIVOX"))
    }
}