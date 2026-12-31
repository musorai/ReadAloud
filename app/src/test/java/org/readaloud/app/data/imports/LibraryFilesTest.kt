// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.WorkState
import org.readaloud.app.ui.screens.home.isHomeFavouriteRating

class LibraryFilesTest {
    @Test
    fun detectsAndMapsUtf8JsonWithoutAFileName() = runTest {
        val file = LibraryFiles.parse("\uFEFF ${LibraryFiles.JSON_TEMPLATE}".byteInputStream())
        val (rows, rejected) = file.read(file.defaultMapping)
        assertEquals(LibraryFileFormat.JSON, file.format)
        assertEquals("The Glass Observatory", rows.single().title)
        assertEquals(5f, rows.single().rating)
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
        assertEquals(listOf(5f, null), rows.map { it.rating })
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
    fun fractionalPayloadAndWholeStarOverrideAreLossless() = runTest {
        val json = LibraryFiles.JSON_TEMPLATE.replace("\"rating\": 5", "\"rating\": 3.25")
        val file = LibraryFiles.parse(json.byteInputStream())
        val (rows, rejected) = file.read(file.defaultMapping)
        assertTrue(rejected.isEmpty())
        assertEquals(3.25f, rows.single().rating)

        val imported = LibraryHolding(
            LibraryHoldingKey(LibraryFileFormat.JSON, "Personal", "id:example-1"),
            rows.single(), null, null, false,
        )
        assertEquals(3.25f, imported.rating)
        assertEquals(5f, imported.copy(ratingOverride = 5, hasRatingOverride = true).rating)
        assertNull(imported.copy(ratingOverride = null, hasRatingOverride = true).rating)
    }

    @Test
    fun numericFiveStarSchedulingAndHomeFavouritesRemainStable() {
        assertTrue(isFiveStarSchedulingRating(5))
        assertTrue(isFiveStarSchedulingRating(5f))
        assertFalse(isFiveStarSchedulingRating(3.75f))
        assertTrue(isHomeFavouriteRating(5f))
        assertTrue(isHomeFavouriteRating(4))
        assertFalse(isHomeFavouriteRating(3.75f))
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

    @Test
    fun ebookOnlyVolumesAppearInTheirConfirmedCollectionWithoutJoiningAnotherAccount() {
        val settings = AppSettings(absUrl = "https://personal.invalid/", absUsername = "reader", absLibraryId = "mine")
        val recording = Book(id = "a1", source = BookSource.ABS_SERVER, title = "Volume 1", author = "Mira Vale")
        val anchor = LibraryHolding(
            LibraryHoldingKey(LibraryFileFormat.KINDLE, "my-library", "one"),
            ImportedBook("Volume 1", "Mira Vale", series = "Observatory", seriesPosition = "1", status = "finished"),
            null, null, false,
            LibraryAudioOption("a1", BookSource.ABS_SERVER, "Volume 1", null, "work-1", "series-id",
                "Observatory", libraryPersonalOrigin(settings)),
        )
        val ebookOnly = anchor.copy(
            key = anchor.key.copy(identity = "two"),
            book = anchor.book.copy(title = "Volume 2", seriesPosition = "2"),
            linkedRecording = null,
        )
        val otherLibrary = ebookOnly.copy(key = ebookOnly.key.copy(library = "someone-else"))
        val namesake = ebookOnly.copy(book = ebookOnly.book.copy(author = "Other Author"))
        val all = listOf(anchor, ebookOnly, otherLibrary, namesake)
        assertEquals(listOf(ebookOnly), all.seriesExtras(BookSource.ABS_SERVER, "series-id", listOf(recording), settings))
        assertTrue(all.seriesExtras(
            BookSource.ABS_SERVER, "series-id", listOf(recording), settings.copy(absLibraryId = "other"),
        ).isEmpty())
        assertTrue(all.seriesExtras(BookSource.ABS_SERVER, "series-id", emptyList(), settings).isEmpty())
        val publicRecording = recording.copy(source = BookSource.KNIGAVUHE, workKey = "work-1")
        assertEquals(listOf(anchor.linkedRecording), all.relatedPersonalSeries("Observatory", listOf(publicRecording), settings))
        assertTrue(all.relatedPersonalSeries("Observatory", listOf(publicRecording.copy(workKey = null)), settings).isEmpty())
        assertTrue(all.relatedPersonalSeries(
            "Observatory", listOf(publicRecording), settings.copy(absLibraryId = "other"),
        ).isEmpty())
    }
}
