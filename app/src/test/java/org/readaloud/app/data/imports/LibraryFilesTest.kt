package org.readaloud.app.data.imports

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.WorkState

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
    fun recognizesGoodreadsAndKeepsOnlyThePersonalRating() = runTest {
        val export = "Book Id,Title,Author,ISBN13,My Rating,Average Rating,Exclusive Shelf,Date Read,Date Added\n" +
            "42,The Glass Observatory,Mira Vale,9781234567897,5,3.5,read,2025/03/01,2025/01/01\n" +
            "51,Fern Hollow,Tess Vale,,0,4.5,to-read,,2025/01/02"
        val file = LibraryFiles.parse(export.byteInputStream())
        val (rows, rejected) = file.read(file.defaultMapping)
        assertEquals(LibraryFileFormat.GOODREADS, file.format)
        assertTrue(rejected.isEmpty())
        assertEquals(listOf(5, null), rows.map { it.rating })
        assertEquals("2025-03-01", rows.first().finishedOn)
        assertEquals("2025-01-01", rows.first().addedOn)
        assertEquals("42", rows.first().externalId)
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

    @Test
    fun explicitUnreadOverridesACompletedImportWhileOtherLinksStayEligible() {
        val finished = LibraryHolding(
            key = LibraryHoldingKey(LibraryFileFormat.KINDLE, "library", "volume-1"),
            book = ImportedBook("Volume 1", status = "finished"),
            completionOverride = null,
            ratingOverride = null,
            hasRatingOverride = false,
            linkedRecording = LibraryAudioOption("audio-1", BookSource.LIBRIVOX, "Volume 1", null, "work-1"),
        )
        val foreignAccount = finished.copy(
            linkedRecording = LibraryAudioOption("audio-2", BookSource.ABS_SERVER, "Volume 2", null, account = "other"),
        )
        val noLink = finished.copy(linkedRecording = null)
        val holdings = listOf(finished, foreignAccount, noLink)
        assertEquals(listOf(finished.linkedRecording), holdings.completedRecordingLinks(AppSettings(), emptyList()))
        assertTrue(holdings.completedRecordingLinks(AppSettings(), listOf(WorkState("work-1", false, 1))).isEmpty())
        assertTrue(holdings.completedRecordingLinks(AppSettings(), listOf(WorkState("rec:LIBRIVOX:audio-1", false, 1))).isEmpty())
    }
}
