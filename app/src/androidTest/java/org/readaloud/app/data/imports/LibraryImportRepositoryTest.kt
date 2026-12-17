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

            val next = parse("Corrected,Author,one,Home,2025-03-02")
            val updated = save(next)
            assertEquals(setOf("Corrected", "Other"), repository.books.first().map { it.title }.toSet())
            assertEquals(1, repository.preview(first, first.defaultMapping).conflicts.size)
            assertTrue(repository.commit(next, next.defaultMapping, repository.preview(next, next.defaultMapping))
                is LibraryImportResult.Changed)

            repository.undo(updated)
            assertEquals(setOf("Original", "Other"), repository.books.first().map { it.title }.toSet())
        } finally {
            database.close()
        }
    }
}
