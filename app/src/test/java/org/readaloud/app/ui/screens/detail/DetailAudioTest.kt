// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter

class DetailAudioTest {
    @get:Rule val folder = TemporaryFolder()
    private val book = Book("isbn", BookSource.LIBRO_FM, "Rivers of London", "Ben Aaronovitch")
    private val track = Chapter("one", book.id, book.source, 1, "One", "")
    private val sample = "https://samples.libro.fm/test.m4a"
    private val store = BookDetails(book, emptyList(), sampleUrl = sample, owned = false, forSale = true)

    @Test fun anonymousSampleDoesNotUnlockTheBook() {
        assertEquals(DetailAudio(sampleUrl = sample), store.detailAudio())
        for (url in listOf(null, "", " ", "not a URL", "file:///unrelated.mp3")) {
            assertEquals(DetailAudio(), store.copy(sampleUrl = url).detailAudio())
        }
    }

    @Test fun manifestRequiresDownloadBeforePlaying() {
        val owned = store.copy(owned = true, chapters = listOf(track))
        assertEquals(DetailAudio(canDownload = true, sampleUrl = sample), owned.detailAudio())
        assertFalse(owned.copy(fromCache = true).detailAudio().canDownload)
        assertFalse(owned.copy(chapters = emptyList()).detailAudio().canDownload)
        assertFalse(owned.copy(owned = false).detailAudio().canDownload)
    }

    @Test fun onlyExistingAudioPlaysIncludingAfterSignOut() {
        val file = folder.newFile()
        val local = store.copy(chapters = listOf(track.copy(localPath = file.path)))
        assertTrue(local.detailAudio().playableIds.isEmpty())
        file.writeText("audio")
        assertEquals(setOf("one"), local.copy(fromCache = true).detailAudio().playableIds)
        assertFalse(local.copy(owned = true).detailAudio().canDownload)
        assertEquals(DetailAudio(), local.copy(owned = true, requiresDrm = true).detailAudio())
        assertTrue(file.delete())
        assertTrue(local.detailAudio().playableIds.isEmpty())
    }

    @Test fun noQueueWhenFirstChapterIsLocked() {
        val yandex = book.copy(source = BookSource.YANDEX_BOOKS)
        val first = track.copy(bookSource = yandex.source, audioUrl = "https://example.org/1")
        val second = first.copy(id = "two", locked = true)
        assertEquals(DetailAudio(), BookDetails(yandex, listOf(second)).detailAudio())
        assertEquals(DetailAudio(setOf("one"), canDownload = true),
            BookDetails(yandex, listOf(first, second)).detailAudio())
    }
    @Test fun youtubeGatesPlayableAndDownloadByFreshDetails() {
        val ytBook = Book("ytv_u1LVuksdknk", BookSource.YOUTUBE, "YT Book", "Channel")
        val c1 = Chapter("ytv_u1LVuksdknk:0", ytBook.id, BookSource.YOUTUBE, 1, "Full", "https://www.youtube.com/readaloud-link/u1LVuksdknk/140", 1000)
        val localOnly = Chapter("ytv_u1LVuksdknk:10", ytBook.id, BookSource.YOUTUBE, 2, "Local", "", 1000, localPath = "/files/a.m4a")
        val invalid = Chapter("bad", ytBook.id, BookSource.YOUTUBE, 3, "Blank", "")
        val fresh = BookDetails(ytBook, listOf(c1, localOnly, invalid), fromCache = false)
        assertEquals(setOf(c1.id, localOnly.id), fresh.detailAudio().playableIds)
        assertTrue(fresh.detailAudio().canDownload)
        // Offline cache read: downloaded local files stay playable, downloads blocked:
        assertEquals(setOf(c1.id, localOnly.id), fresh.copy(fromCache = true).detailAudio().playableIds)
        assertFalse(fresh.copy(fromCache = true).detailAudio().canDownload)
        assertFalse(fresh.copy(chapters = emptyList()).detailAudio().canDownload)
    }
}
