// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase

@RunWith(AndroidJUnit4::class)
class LibraryImportRepositoryTest {
    @Test
    fun previewIsReadOnlyAndCommitUndoRetainIndependentCollections() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<android.content.Context>(),
            ReadAloudDatabase::class.java,
        ).build()
        try {
            val repository = LibraryImportRepository(database)
            suspend fun parse(rows: String) = LibraryCsv.parse("title,author,id,library,updated_on\n$rows".byteInputStream())
            suspend fun save(file: ParsedLibraryFile): Long {
                val preview = repository.preview(file, file.defaultMapping)
                return (repository.commit(file, file.defaultMapping, preview) as LibraryImportResult.Saved).batchId
            }
            val first = parse("Original,Author,one,Home,2025-03-01\nOther,Writer,one,Work,2025-03-01")
            val preview = repository.preview(first, first.defaultMapping)
            assertEquals(2, preview.additions.size)
            assertTrue(repository.books.first().isEmpty())
            save(first)
            assertEquals(2, repository.preview(first, first.defaultMapping).duplicates)

            val original = repository.holdings.first().single { it.book.title == "Original" }
            repository.setCompletion(original.key, LibraryReadingStatus.FINISHED)
            repository.setRating(original.key, 5)

            val next = parse("Corrected,Author,one,Home,2025-03-02")
            val updated = save(next)
            assertEquals(setOf("Corrected", "Other"), repository.books.first().map { it.title }.toSet())
            assertEquals(1, repository.preview(first, first.defaultMapping).conflicts.size)
            assertTrue(repository.commit(next, next.defaultMapping, repository.preview(next, next.defaultMapping))
                is LibraryImportResult.Changed)

            val corrected = repository.holdings.first().single { it.key == original.key }
            assertEquals(LibraryReadingStatus.FINISHED, corrected.status)
            assertEquals(5f, corrected.rating)
            assertEquals(5, database.libraryImportDao().getEdit(
                original.key.source.name, original.key.library, original.key.identity,
            )!!.rating)
            repository.setRating(original.key, null)
            repository.undo(updated)
            val restored = repository.holdings.first().single { it.key == original.key }
            assertEquals("Original", restored.book.title)
            assertEquals(LibraryReadingStatus.FINISHED, restored.status)
            assertEquals(null, restored.rating)
            assertTrue(restored.hasRatingOverride)
            val other = repository.holdings.first().single { it.book.title == "Other" }
            assertEquals(LibraryReadingStatus.UNKNOWN, other.status)
            assertTrue(!other.hasRatingOverride)
            repository.restoreImportedRating(original.key)
            repository.setCompletion(original.key, null)
            val imported = repository.holdings.first().single { it.key == original.key }
            assertEquals(LibraryReadingStatus.UNKNOWN, imported.status)
            assertTrue(!imported.hasRatingOverride)

            val quarterFile = LibraryCsv.parse(
                "title,author,id,library,rating\nQuarter,Author,quarter,Home,3.25".byteInputStream(),
            )
            save(quarterFile)
            val quarter = repository.holdings.first().single { it.book.title == "Quarter" }
            assertEquals(3.25f, quarter.rating)
            assertEquals(null, database.libraryImportDao().getEdit("CSV", "Home", "id:quarter"))
            repository.setRating(quarter.key, 5)
            val overridden = repository.holdings.first().single { it.key == quarter.key }
            assertEquals(5f, overridden.rating)
            assertEquals(3.25f, overridden.book.rating)
            assertEquals(5, database.libraryImportDao().getEdit("CSV", "Home", "id:quarter")!!.rating)
        } finally {
            database.close()
        }
    }
}
