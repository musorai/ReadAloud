// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity

/**
 * Phase 0 non-schema chapter scoping + cross-owner PK collision honesty
 * (`ChapterDao` real Room SQL against an in-memory database, same setup as
 * [ChapterDaoTest]/[ServerCopyDaoTest]).
 *
 * `chapters.id` is still a global PK today, so two books can present the same
 * chapter id. Reads and download/url mutations must be scoped by
 * `(id, book_id, book_source)` and never touch another book's row, and
 * [ChapterDao.cacheChapters] must never overwrite/delete a different book's
 * row when an incoming chapter id collides with it.
 */
@RunWith(AndroidJUnit4::class)
class ChapterDaoScopeTest {

    private lateinit var database: ReadAloudDatabase
    private lateinit var chapterDao: ChapterDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
        chapterDao = database.chapterDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    private suspend fun seedBook(id: String, source: String) {
        database.bookDao().insertOrIgnore(
            BookEntity(
                id = id,
                source = source,
                title = "Book $id/$source",
                author = "Author",
                genre = null,
                description = null,
                coverUrl = null,
                durationMs = null,
            ),
        )
    }

    private fun chapter(
        id: String,
        bookId: String,
        source: String,
        position: Int = 1,
        title: String = "Title $id",
        audioUrl: String = "https://example.test/$bookId/$source/$id.mp3",
    ) = ChapterEntity(
        id = id,
        bookId = bookId,
        bookSource = source,
        position = position,
        title = title,
        audioUrl = audioUrl,
        durationMs = 60_000L,
    )

    @Test
    fun getChapterAndUpdateDownloadStatusAreScopedAndNeverMutateAnotherBook() = runTest {
        seedBook("book-a", "LIBRIVOX")
        seedBook("book-b", "LIBRIVOX")
        seedBook("book-a", "KNIGAVUHE") // same bookId string, different source

        chapterDao.insertOrIgnore(chapter("shared-ch", bookId = "book-a", source = "LIBRIVOX", title = "Owner row"))
        // Downloaded on book A.
        chapterDao.updateDownloadStatus("shared-ch", "book-a", "LIBRIVOX", true, "/files/bookA/shared-ch.mp3", 111L)

        // 1. Scoped read: right id, wrong book_id or wrong book_source -> null.
        assertNotNull(chapterDao.getChapter("shared-ch", "book-a", "LIBRIVOX"))
        assertNull(chapterDao.getChapter("shared-ch", "book-b", "LIBRIVOX"))
        assertNull(chapterDao.getChapter("shared-ch", "book-a", "KNIGAVUHE"))

        val ownerBefore = chapterDao.getChapter("shared-ch", "book-a", "LIBRIVOX")!!
        assertTrue(ownerBefore.isDownloaded)

        // 2. Another book (same source) tries to mark shared-ch un-downloaded / downloaded elsewhere.
        chapterDao.updateDownloadStatus("shared-ch", "book-b", "LIBRIVOX", false, null, 0L)
        chapterDao.updateDownloadStatus("shared-ch", "book-b", "LIBRIVOX", true, "/files/bookB/wrong.mp3", 999L)
        assertEquals(ownerBefore, chapterDao.getChapter("shared-ch", "book-a", "LIBRIVOX")!!)

        // 3. Same bookId string but different source also must not mutate book A.
        chapterDao.updateDownloadStatus("shared-ch", "book-a", "KNIGAVUHE", false, null, 0L)
        chapterDao.updateDownloadStatus("shared-ch", "book-a", "KNIGAVUHE", true, "/files/kv/wrong.mp3", 888L)
        assertEquals(ownerBefore, chapterDao.getChapter("shared-ch", "book-a", "LIBRIVOX")!!)

        // Positive control: book A's own scope DOES update book A's row.
        chapterDao.updateDownloadStatus("shared-ch", "book-a", "LIBRIVOX", false, null, 0L)
        val afterOwnerUpdate = chapterDao.getChapter("shared-ch", "book-a", "LIBRIVOX")!!
        assertFalse(afterOwnerUpdate.isDownloaded)
        assertNull(afterOwnerUpdate.localPath)
    }

    @Test
    fun updateAudioUrlAndMarkUnitDownloadedAreScopedAndNeverMutateAnotherBook() = runTest {
        seedBook("book-a", "LIBRIVOX")
        seedBook("book-b", "AKNINGA")
        chapterDao.insertOrIgnore(
            chapter("ch1", bookId = "book-a", source = "LIBRIVOX", audioUrl = "https://bookA.test/orig.mp3")
                .copy(urlResolvedAt = 50L),
        )
        chapterDao.insertOrIgnore(chapter("ch2", bookId = "book-a", source = "LIBRIVOX", position = 2))

        val ch1Before = chapterDao.getChapter("ch1", "book-a", "LIBRIVOX")!!
        val ch2Before = chapterDao.getChapter("ch2", "book-a", "LIBRIVOX")!!

        // Book B's worker resolves audio URLs / downloads unit containing colliding ids.
        chapterDao.updateAudioUrl("ch1", "book-b", "AKNINGA", "https://bookB.test/rotated.mp3", 7777L)
        chapterDao.updateAudioUrl("ch1", "book-a", "AKNINGA", "https://wrongSource.test/x.mp3", 8888L)
        assertEquals(ch1Before, chapterDao.getChapter("ch1", "book-a", "LIBRIVOX")!!)

        chapterDao.markUnitDownloaded("book-b", "AKNINGA", listOf("ch1", "ch2"), "/files/bookB/unit.mp3", 1234L)
        assertEquals(ch1Before, chapterDao.getChapter("ch1", "book-a", "LIBRIVOX")!!)
        assertEquals(ch2Before, chapterDao.getChapter("ch2", "book-a", "LIBRIVOX")!!)
        assertFalse(chapterDao.getChapter("ch1", "book-a", "LIBRIVOX")!!.isDownloaded)
        assertFalse(chapterDao.getChapter("ch2", "book-a", "LIBRIVOX")!!.isDownloaded)

        // Positive controls: book A's own scope updates its rows.
        chapterDao.updateAudioUrl("ch1", "book-a", "LIBRIVOX", "https://bookA.test/rotated.mp3", 4242L)
        val rotated = chapterDao.getChapter("ch1", "book-a", "LIBRIVOX")!!
        assertEquals("https://bookA.test/rotated.mp3", rotated.audioUrl)
        assertEquals(4242L, rotated.urlResolvedAt)

        chapterDao.markUnitDownloaded("book-a", "LIBRIVOX", listOf("ch1", "ch2"), "/files/bookA/unit.mp3", 5678L)
        assertTrue(chapterDao.getChapter("ch1", "book-a", "LIBRIVOX")!!.isDownloaded)
        assertTrue(chapterDao.getChapter("ch2", "book-a", "LIBRIVOX")!!.isDownloaded)
        assertEquals("/files/bookA/unit.mp3", chapterDao.getChapter("ch2", "book-a", "LIBRIVOX")!!.localPath)
    }

    @Test
    fun reattachStaleDownloadLinksOnlyTouchesItsOwnBooksRows() = runTest {
        seedBook("book-a", "LIBRIVOX")
        seedBook("book-b", "LIBRIVOX")
        // Book B has a row with id "stale-id"? Global PK prevents two rows with same id,
        // so give book A a stale+visible pair AND book B a separate visible row sharing
        // nothing — also seed a book B row whose id matches book A's stale row position/title
        // cannot share PK. Instead verify reattach only updates book A rows by checking a
        // third book's unflagged row that happens to share position/title stays untouched.
        chapterDao.insertOrIgnore(chapter("a-visible", "book-a", "LIBRIVOX", position = 1, title = "One"))
        chapterDao.insertOrIgnore(
            chapter("a-stale", "book-a", "LIBRIVOX", position = 1, title = "One")
                .copy(isStale = true, isDownloaded = true, localPath = "/files/a-stale.mp3", downloadedAt = 321L),
        )
        chapterDao.insertOrIgnore(chapter("b-visible", "book-b", "LIBRIVOX", position = 1, title = "One"))

        chapterDao.reattachStaleDownloadLinks("book-a", "LIBRIVOX")

        val aVisible = chapterDao.getChapter("a-visible", "book-a", "LIBRIVOX")!!
        assertTrue(aVisible.isDownloaded)
        assertEquals("/files/a-stale.mp3", aVisible.localPath)
        val aStale = chapterDao.getChapter("a-stale", "book-a", "LIBRIVOX")!!
        assertFalse(aStale.isDownloaded)
        assertNull(aStale.localPath)
        assertEquals(chapter("b-visible", "book-b", "LIBRIVOX", position = 1, title = "One"), chapterDao.getChapter("b-visible", "book-b", "LIBRIVOX"))
    }

    @Test
    fun cacheChaptersCrossOwnerCollisionLeavesOwnerUntouchedAndCachesNonCollidingRows() = runTest {
        seedBook("b1", "LIBRIVOX")
        seedBook("b2", "KNIGAVUHE")
        seedBook("b1", "AKNINGA") // same bookId string as b1, different source

        chapterDao.cacheChapters(
            "b1", "LIBRIVOX",
            listOf(
                chapter("shared", "b1", "LIBRIVOX", position = 1, title = "Book1 Original Title", audioUrl = "https://b1.test/shared.mp3"),
                chapter("b1-own", "b1", "LIBRIVOX", position = 2, title = "Book1 Second", audioUrl = "https://b1.test/own.mp3"),
            ),
        )
        chapterDao.updateDownloadStatus("shared", "b1", "LIBRIVOX", true, "/files/b1/shared.mp3", 555L)
        val b1SharedBefore = chapterDao.getChapter("shared", "b1", "LIBRIVOX")!!
        assertTrue(b1SharedBefore.isDownloaded)

        // Book 2's cache carries an incoming row with the SAME chapter PK "shared" plus its own non-colliding rows.
        chapterDao.cacheChapters(
            "b2", "KNIGAVUHE",
            listOf(
                chapter("shared", "b2", "KNIGAVUHE", position = 5, title = "Book2 COLLIDING Title", audioUrl = "https://b2.test/collide.mp3")
                    .copy(isDownloaded = true, localPath = "/evil/b2.mp3", downloadedAt = 999L),
                chapter("b2-new", "b2", "KNIGAVUHE", position = 6, title = "Book2 New Chapter", audioUrl = "https://b2.test/new.mp3"),
            ),
        )

        // Book 1's row is 100% untouched (title, position, audioUrl, download flags, timestamps, is_stale).
        assertEquals(b1SharedBefore, chapterDao.getChapter("shared", "b1", "LIBRIVOX")!!)
        // Book 2's colliding id row was NOT inserted under book 2; its non-colliding row WAS inserted.
        assertNull(chapterDao.getChapter("shared", "b2", "KNIGAVUHE"))
        val b2Rows = chapterDao.getChapters("b2", "KNIGAVUHE")
        assertEquals(listOf("b2-new"), b2Rows.map { it.id })
        assertEquals("Book2 New Chapter", b2Rows.single().title)
        // Book 1's listing still has exactly its own two rows.
        assertEquals(setOf("shared", "b1-own"), chapterDao.getChapters("b1", "LIBRIVOX").map { it.id }.toSet())

        // Same bookId string, DIFFERENT source also cannot hijack b1/LIBRIVOX's row.
        chapterDao.cacheChapters(
            "b1", "AKNINGA",
            listOf(chapter("shared", "b1", "AKNINGA", position = 9, title = "AKN cross-source collision", audioUrl = "https://akn.test/x.mp3")),
        )
        assertEquals(b1SharedBefore, chapterDao.getChapter("shared", "b1", "LIBRIVOX")!!)
        assertTrue(chapterDao.getChapters("b1", "AKNINGA").isEmpty())

        // Book 1 re-cache with new metadata for its OWN chapter updates normally.
        chapterDao.cacheChapters(
            "b1", "LIBRIVOX",
            listOf(
                chapter("shared", "b1", "LIBRIVOX", position = 1, title = "Book1 Updated Title", audioUrl = "https://b1.test/refreshed.mp3"),
                chapter("b1-own", "b1", "LIBRIVOX", position = 2, title = "Book1 Second", audioUrl = "https://b1.test/own.mp3"),
            ),
        )
        val b1AfterOwnRecache = chapterDao.getChapter("shared", "b1", "LIBRIVOX")!!
        assertEquals("Book1 Updated Title", b1AfterOwnRecache.title)
        assertEquals("https://b1.test/refreshed.mp3", b1AfterOwnRecache.audioUrl)
        assertTrue("download flag still survives own re-cache", b1AfterOwnRecache.isDownloaded)
        assertEquals("/files/b1/shared.mp3", b1AfterOwnRecache.localPath)
        assertEquals(555L, b1AfterOwnRecache.downloadedAt)
    }
}
