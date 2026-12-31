// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
 * The F1.2 chapter re-cache contract (review remediation plan, findings C1/A1):
 * refreshes update provider-owned fields only, download state survives, stale
 * rows are dropped only when not downloaded, an empty list is a no-op, and a
 * book re-cache can no longer destroy its chapters (the C1 cascade).
 */
@RunWith(AndroidJUnit4::class)
class ChapterDaoTest {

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

    private fun seedBook(id: String = "b1", source: String = "LIBRIVOX") {
        kotlinx.coroutines.runBlocking {
            database.bookDao().insertOrIgnore(
                BookEntity(
                    id = id,
                    source = source,
                    title = "Book",
                    author = "Author",
                    genre = null,
                    description = null,
                    coverUrl = null,
                    durationMs = null,
                ),
            )
        }
    }

    private fun chapter(
        id: String,
        bookId: String = "b1",
        source: String = "LIBRIVOX",
        position: Int = 1,
        title: String = "Chapter $id",
        audioUrl: String = "https://example.test/$id.mp3",
    ) = ChapterEntity(
        id = id,
        bookId = bookId,
        bookSource = source,
        position = position,
        title = title,
        audioUrl = audioUrl,
        durationMs = 60_000L,
    )

    private suspend fun seedDownloadedChapter(chapter: ChapterEntity, path: String = "/data/${chapter.id}.mp3") {
        chapterDao.insertOrIgnore(chapter)
        chapterDao.updateDownloadStatus(chapter.id, chapter.bookId, chapter.bookSource, true, path, 777L)
    }

    @Test
    fun cacheChaptersInsertsNewRows() = runTest {
        seedBook()
        chapterDao.cacheChapters(
            "b1", "LIBRIVOX",
            listOf(chapter("c1", position = 1), chapter("c2", position = 2)),
        )
        val rows = chapterDao.getChapters("b1", "LIBRIVOX")
        assertEquals(listOf("c1", "c2"), rows.map { it.id })
    }

    @Test
    fun refreshUpdatesFieldsButKeepsDownloadState() = runTest {
        seedBook()
        seedDownloadedChapter(chapter("c1", title = "Old Title"))
        chapterDao.updateAudioUrl("c1", "b1", "LIBRIVOX", "https://example.test/resolved.mp3", 4242L)
        chapterDao.cacheChapters(
            "b1", "LIBRIVOX",
            listOf(chapter("c1", title = "New Title", audioUrl = "https://example.test/fresh.mp3")),
        )
        val row = chapterDao.getChapter("c1", "b1", "LIBRIVOX")!!
        assertEquals("New Title", row.title)
        assertEquals("https://example.test/fresh.mp3", row.audioUrl)
        assertTrue("download flag survives a chapter refresh", row.isDownloaded)
        assertEquals("local path survives a chapter refresh", "/data/c1.mp3", row.localPath)
        assertEquals(777L, row.downloadedAt)
        assertEquals("a re-cache without a stamp keeps the stored url_resolved_at", 4242L, row.urlResolvedAt)
    }

    @Test
    fun bookReCacheKeepsItsChapters() = runTest {
        // THE C1 regression: REPLACE deleted chapters through the FK cascade
        // whenever the book was re-cached. The new write path must not.
        seedBook()
        chapterDao.cacheChapters("b1", "LIBRIVOX", listOf(chapter("c1"), chapter("c2")))
        seedDownloadedChapter(chapter("c2"))
        database.bookDao().cacheMetadata(
            BookEntity(
                id = "b1", source = "LIBRIVOX", title = "Book (2nd ed.)", author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = 120_000,
            ),
        )
        assertEquals("Book (2nd ed.)", database.bookDao().getById("b1", "LIBRIVOX")!!.title)
        assertEquals(2, chapterDao.getChapters("b1", "LIBRIVOX").size)
        assertTrue(chapterDao.getChapter("c2", "b1", "LIBRIVOX")!!.isDownloaded)
    }

    @Test
    fun bookmarkingADownloadedBookKeepsItsChapters() = runTest {
        seedBook()
        seedDownloadedChapter(chapter("c1"))
        // The setBookmarked path on an already-cached book.
        database.bookDao().insertOrIgnore(
            BookEntity(
                id = "b1", source = "LIBRIVOX", title = "Book", author = "Author",
                genre = null, description = null, coverUrl = null, durationMs = null,
            ),
        )
        database.bookDao().setBookmarked("b1", "LIBRIVOX", true)
        val book = database.bookDao().getById("b1", "LIBRIVOX")!!
        assertTrue(book.isBookmarked)
        assertTrue(chapterDao.getChapter("c1", "b1", "LIBRIVOX")!!.isDownloaded)
    }

    @Test
    fun shrunkListDeletesStaleRowsOnlyWhenNotDownloaded() = runTest {
        seedBook()
        seedDownloadedChapter(chapter("c3", position = 3))
        chapterDao.cacheChapters(
            "b1", "LIBRIVOX",
            listOf(
                chapter("c1"), chapter("c2"),
                chapter("c3", position = 3), chapter("c4", position = 4),
            ),
        )
        // The source now lists only c1/c2: the stale NOT-downloaded c4 goes...
        chapterDao.cacheChapters("b1", "LIBRIVOX", listOf(chapter("c1"), chapter("c2")))
        val ids = chapterDao.getChapters("b1", "LIBRIVOX").map { it.id }
        assertTrue("the downloaded stale row c3 stays", "c3" in ids)
        assertTrue("the stale not-downloaded row c4 is gone", "c4" !in ids)

        // ...and an even smaller list still keeps the downloaded stale row
        // (for the F4.6 reconciler or an explicit user delete).
        chapterDao.cacheChapters("b1", "LIBRIVOX", listOf(chapter("c1")))
        val idsAfter = chapterDao.getChapters("b1", "LIBRIVOX").map { it.id }
        assertTrue("the downloaded stale row stays", "c3" in idsAfter)
        assertTrue("the fresh not-downloaded row is gone", "c2" !in idsAfter)
    }

    @Test
    fun emptyListIsANoOp() = runTest {
        seedBook()
        seedDownloadedChapter(chapter("c1"))
        chapterDao.cacheChapters("b1", "LIBRIVOX", listOf(chapter("c2")))
        chapterDao.cacheChapters("b1", "LIBRIVOX", emptyList())
        val ids = chapterDao.getChapters("b1", "LIBRIVOX").map { it.id }
        assertEquals(setOf("c1", "c2"), ids.toSet())
    }

    @Test
    fun sharedLocalPathStaysSharedAcrossAResolvedUnit() = runTest {
        // akniga stores one file per book: several chapters share one path.
        // A re-cache must keep both rows pointing at the same file.
        seedBook(source = "AKNINGA")
        seedDownloadedChapter(chapter("a1", source = "AKNINGA"), path = "/data/one.mp3")
        seedDownloadedChapter(chapter("a2", source = "AKNINGA", position = 2), path = "/data/one.mp3")
        chapterDao.cacheChapters(
            "b1", "AKNINGA",
            listOf(
                chapter("a1", source = "AKNINGA", audioUrl = "https://example.test/rotated.mp3"),
                chapter("a2", source = "AKNINGA", position = 2, audioUrl = "https://example.test/rotated.mp3"),
            ),
        )
        val rows = chapterDao.getChapters("b1", "AKNINGA")
        assertEquals(listOf("/data/one.mp3", "/data/one.mp3"), rows.map { it.localPath })
        assertTrue(rows.all { it.isDownloaded })
    }

    @Test
    fun largeCatalogShrunkAndSameListsDeleteExactlyTheStaleRows() = runTest {
        // Review-fix regression: a chunked NOT IN delete wiped every
        // non-downloaded row of the OTHER chunks once the book had more
        // chapters than the chunk size. The stale set is computed in Kotlin;
        // the chunked delete is a positive IN over exactly the stale ids.
        seedBook()
        val all = (1..1200).map { index -> chapter("c$index", position = index) }
        chapterDao.cacheChapters("b1", "LIBRIVOX", all)
        assertEquals(1200, chapterDao.getChapters("b1", "LIBRIVOX").size)

        // The SAME list again: nothing is deleted.
        chapterDao.cacheChapters("b1", "LIBRIVOX", all)
        assertEquals(1200, chapterDao.getChapters("b1", "LIBRIVOX").size)

        // One stale row carries download state: it must survive the shrink.
        chapterDao.updateDownloadStatus("c1200", "b1", "LIBRIVOX", true, "/data/c1200.mp3", 1L)
        chapterDao.cacheChapters("b1", "LIBRIVOX", all.take(600))
        val rows = chapterDao.getChapters("b1", "LIBRIVOX").map { it.id }
        assertEquals(601, rows.size) // 600 fresh + the downloaded stale c1200
        assertEquals((1..600).map { "c$it" } + "c1200", rows.sortedBy { it.removePrefix("c").toInt() })
    }

    @Test
    fun updateAudioUrlWritesTheResolvedStamp() = runTest {
        seedBook()
        chapterDao.cacheChapters("b1", "LIBRIVOX", listOf(chapter("c1")))
        chapterDao.updateAudioUrl("c1", "b1", "LIBRIVOX", "https://example.test/rotated.mp3", 4242L)
        val row = chapterDao.getChapter("c1", "b1", "LIBRIVOX")!!
        assertEquals("https://example.test/rotated.mp3", row.audioUrl)
        assertEquals(4242L, row.urlResolvedAt)
    }

    @Test
    fun explicitDeleteStillCascades() = runTest {
        seedBook()
        seedDownloadedChapter(chapter("c1"))
        chapterDao.cacheChapters("b1", "LIBRIVOX", listOf(chapter("c2")))
        database.bookDao().delete("b1", "LIBRIVOX")
        assertNull(database.bookDao().getById("b1", "LIBRIVOX"))
        assertTrue(chapterDao.getChapters("b1", "LIBRIVOX").isEmpty())
    }

    @Test
    fun updateDownloadStatusClearsStateWhenMarkedNotDownloaded() = runTest {
        seedBook()
        seedDownloadedChapter(chapter("c1"))
        chapterDao.updateDownloadStatus("c1", "b1", "LIBRIVOX", false, null, 0L)
        val row = chapterDao.getChapter("c1", "b1", "LIBRIVOX")!!
        assertTrue(!row.isDownloaded)
        assertNull(row.localPath)
        assertNull(row.downloadedAt)
        assertNotNull(row.title)
    }

    // --- The stale marker (F2 review findings 5/6): kept stale downloaded
    // --- rows are MARKED and excluded from the visible-chapters read. ---

    @Test
    fun keptStaleRowsAreMarkedAndHiddenFromTheVisibleRead() = runTest {
        seedBook()
        chapterDao.cacheChapters(
            "b1",
            "LIBRIVOX",
            listOf(chapter("c1", position = 1), chapter("c2", position = 2)),
        )
        // A downloaded row whose id will leave the listing (the IA re-scan case).
        chapterDao.insertOrIgnore(
            chapter("c0-old", position = 1)
                .copy(isDownloaded = true, localPath = "/old/c0.mp3", downloadedAt = 100L),
        )
        // Re-cache with a listing that no longer contains c0-old.
        chapterDao.cacheChapters(
            "b1",
            "LIBRIVOX",
            listOf(chapter("c1", position = 1), chapter("c2", position = 2)),
        )

        // The stale row survives on disk (the F4.6 reconciler owns it)...
        val stored = chapterDao.getChapter("c0-old", "b1", "LIBRIVOX")
        assertNotNull("the stale downloaded row must be kept", stored)
        assertTrue("and it must be MARKED stale", stored!!.isStale)
        assertTrue(stored.isDownloaded)

        // ...but the visible read returns only the current listing's rows.
        val visible = chapterDao.getVisibleChapters("b1", "LIBRIVOX")
        assertEquals(listOf("c1", "c2"), visible.map { it.id })
    }

    @Test
    fun reCachedListingRowsLoseTheStaleMark() = runTest {
        seedBook()
        chapterDao.cacheChapters("b1", "LIBRIVOX", listOf(chapter("c1")))
        chapterDao.insertOrIgnore(
            chapter("c2-old", position = 2)
                .copy(isDownloaded = true, localPath = "/old/c2.mp3", downloadedAt = 100L),
        )
        // First re-cache: c2-old leaves the listing and is marked.
        chapterDao.cacheChapters("b1", "LIBRIVOX", listOf(chapter("c1")))
        assertTrue(chapterDao.getChapter("c2-old", "b1", "LIBRIVOX")!!.isStale)

        // A later listing BRINGS the id back (a flaky source): the mark clears.
        chapterDao.cacheChapters(
            "b1",
            "LIBRIVOX",
            listOf(chapter("c1"), chapter("c2-old", position = 2)),
        )
        val row = chapterDao.getChapter("c2-old", "b1", "LIBRIVOX")!!
        assertTrue("a row back in the listing is visible again", !row.isStale)
        assertEquals(2, chapterDao.getVisibleChapters("b1", "LIBRIVOX").size)
    }
}
