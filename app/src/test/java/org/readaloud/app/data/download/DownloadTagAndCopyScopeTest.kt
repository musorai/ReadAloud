// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for Phase 0 non-schema collision guards:
 * - source-scoped download `bookTag` + filtered `legacyBookTag` predicate;
 * - destination-scoped ABS copy work naming / scope key + stable book tag.
 */
class DownloadTagAndCopyScopeTest {

    @Test
    fun bookTagIsSourceScopedAndLegacyTagFormatIsPreservedForLookupOnly() {
        assertEquals("book:LIBRIVOX:same", ChapterDownloadWorker.bookTag("same", "LIBRIVOX"))
        assertEquals("book:ABS_SERVER:same", ChapterDownloadWorker.bookTag("same", "ABS_SERVER"))
        assertNotEquals(
            ChapterDownloadWorker.bookTag("same", "LIBRIVOX"),
            ChapterDownloadWorker.bookTag("same", "ABS_SERVER"),
        )
        assertNotEquals(
            ChapterDownloadWorker.bookTag("same", "LIBRIVOX"),
            ChapterDownloadWorker.legacyBookTag("same"),
        )
        assertEquals("book:same", ChapterDownloadWorker.legacyBookTag("same"))
        // Unchanged workTag / workName formats.
        assertEquals("download:LIBRIVOX:same", ChapterDownloadWorker.workTag("same", "LIBRIVOX"))
        assertEquals("download:LIBRIVOX:same:c1", ChapterDownloadWorker.workName("same", "LIBRIVOX", "c1"))
    }

    @Test
    fun legacyDownloadFilterMatchesOnlyTheSameSourceAndBook() {
        assertTrue(ChapterDownloadWorker.isLegacyDownloadForBook("b1", "LIBRIVOX", "b1", "LIBRIVOX"))
        assertTrue("null input bookId allowed when legacy tag already matched bookId",
            ChapterDownloadWorker.isLegacyDownloadForBook(null, "LIBRIVOX", "b1", "LIBRIVOX"))

        assertFalse("never guess a missing source",
            ChapterDownloadWorker.isLegacyDownloadForBook("b1", null, "b1", "LIBRIVOX"))
        assertFalse("null bookId and null source never match",
            ChapterDownloadWorker.isLegacyDownloadForBook(null, null, "b1", "LIBRIVOX"))
        assertFalse("another source with the SAME bookId must never match",
            ChapterDownloadWorker.isLegacyDownloadForBook("b1", "AKNINGA", "b1", "LIBRIVOX"))
        assertFalse("another bookId in inputData must never match",
            ChapterDownloadWorker.isLegacyDownloadForBook("b2", "LIBRIVOX", "b1", "LIBRIVOX"))
    }

    @Test
    fun destinationScopeKeySeparatesServerLibraryAndFolder() {
        val base = AbsCopyDestination("http://abs.example", "lib1", "fold1")
        val baseScope = AbsCopyWorker.destinationScopeKey(base)
        assertTrue(baseScope.length == 16 && baseScope.all { it in "0123456789abcdef" })
        assertEquals(baseScope, AbsCopyWorker.destinationScopeKey(base))

        assertNotEquals(baseScope, AbsCopyWorker.destinationScopeKey(base.copy(serverUrl = "http://other.example")))
        assertNotEquals(baseScope, AbsCopyWorker.destinationScopeKey(base.copy(serverUrl = "https://abs.example")))
        assertNotEquals(baseScope, AbsCopyWorker.destinationScopeKey(base.copy(libraryId = "lib2")))
        assertNotEquals(baseScope, AbsCopyWorker.destinationScopeKey(base.copy(folderId = "fold2")))
    }

    @Test
    fun destinationScopeKeyNormalizesServerTrailingSlash() {
        val noSlash = AbsCopyDestination("http://abs.example", "lib1", "fold1")
        val withSlash = AbsCopyDestination("http://abs.example/", "lib1", "fold1")
        val padded = AbsCopyDestination("  http://abs.example/  ", "lib1", "fold1")
        assertEquals(
            AbsCopyWorker.destinationScopeKey(noSlash),
            AbsCopyWorker.destinationScopeKey(withSlash),
        )
        assertEquals(
            AbsCopyWorker.destinationScopeKey(noSlash),
            AbsCopyWorker.destinationScopeKey(padded),
        )
    }

    @Test
    fun destinationScopedWorkNamesDifferWhileBookTagStaysStable() {
        val bookKey = "LIBRIVOX:book1"
        val destA = AbsCopyDestination("http://abs-a.example", "lib1", "fold1")
        val destB = AbsCopyDestination("http://abs-b.example", "lib1", "fold1")
        val nameA = AbsCopyWorker.workName(bookKey, AbsCopyWorker.destinationScopeKey(destA))
        val nameB = AbsCopyWorker.workName(bookKey, AbsCopyWorker.destinationScopeKey(destB))

        assertNotEquals("two destinations of the same bookKey must get distinct unique names", nameA, nameB)
        assertTrue(nameA.startsWith("abs-copy:") && nameA.endsWith(":$bookKey"))
        assertTrue(nameB.startsWith("abs-copy:") && nameB.endsWith(":$bookKey"))
        assertEquals("abs-copy:$bookKey", AbsCopyWorker.legacyWorkName(bookKey))
        assertNotEquals(AbsCopyWorker.legacyWorkName(bookKey), nameA)
        assertEquals("copy:$bookKey", AbsCopyWorker.COPY_BOOK_TAG_PREFIX + bookKey)
    }
}
