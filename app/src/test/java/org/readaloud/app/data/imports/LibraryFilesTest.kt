package org.readaloud.app.data.imports

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryFilesTest {
    @Test
    fun detectsAndMapsUtf8JsonWithoutAFileName() = runTest {
        val file = LibraryFiles.parse("\uFEFF ${LibraryFiles.JSON_TEMPLATE}".byteInputStream())
        val (rows, rejected) = file.read(file.defaultMapping)
        assertEquals(LibraryFileFormat.JSON, file.format)
        assertEquals("The Glass Observatory", rows.single().title)
        assertEquals(5, rows.single().rating)
        assertTrue(rejected.isEmpty())
    }

    @Test
    fun detectsCsvAndRejectsNestedOrTruncatedJson() = runTest {
        assertEquals(LibraryFileFormat.CSV, LibraryFiles.parse(LibraryCsv.TEMPLATE.byteInputStream()).format)
        for (text in listOf("""[{"title":{"nested":1},"author":"Name"}]""", """[{"title":"unfinished"}""")) {
            val issue = try {
                LibraryFiles.parse(text.byteInputStream())
                null
            } catch (failure: ImportReadException) {
                failure.issue
            }
            assertEquals(ImportIssue.INVALID_JSON, issue)
        }
    }
}
