// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AmazonLibraryArchiveTest {
    @get:Rule val cache = TemporaryFolder()

    @Test
    fun kindleReadsOnlyActiveOwnedEbooksAndExactCompletionIds() = runTest {
        val file = LibraryFiles.parse(zip(
            "Digital.Content.Ownership/one.json" to kindle("B012345678", "The Glass Observatory", "Purchase"),
            "Digital.Content.Ownership/sample.json" to kindle("B012345679", "A sample", "Sample"),
            "Reading Insights/UserUniqueTitlesCompleted.csv" to "ASIN,Unknown Date\nB012345678,2025-05-01",
            "Unrelated/device.csv" to "otherwise private data",
        ).inputStream(), cache.root)
        val (books, rejected) = file.read(file.defaultMapping)
        assertEquals(LibraryFileFormat.KINDLE, file.format)
        assertTrue(rejected.isEmpty())
        assertEquals("The Glass Observatory", books.single().title)
        assertEquals("finished", books.single().status)
        assertEquals("2025-02-03", books.single().addedOn)
        assertTrue(cache.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun audibleReadsOnlyTheLibraryEntryAndKeepsNarratorAndSeries() = runTest {
        val file = LibraryFiles.parse(zip(
            "Library/Library.csv" to "ASIN,Title,Authors,Narrators,Series,Purchase Date,Finished\n" +
                "B012345678,The Glass Observatory,Mira Vale,Ada Bell,Observatory,2025-01-01,Yes",
            "Listening/Listening.csv" to "ASIN,Unrelated\nB012345679,private",
        ).inputStream(), cache.root)
        val (books, rejected) = file.read(file.defaultMapping)
        assertEquals(LibraryFileFormat.AUDIBLE, file.format)
        assertTrue(rejected.isEmpty())
        assertEquals("Ada Bell", books.single().narrator)
        assertEquals("Observatory", books.single().series)
        assertEquals("finished", books.single().status)
        assertTrue(cache.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun refusesMixedSourcesOversizedEntriesAndTruncatedArchivesAndRemovesStaging() = runTest {
        val fixtures = listOf(
            zip("Digital.Content.Ownership/one.json" to kindle("B012345678", "One", "Purchase"),
                "Library/Library.csv" to "ASIN,Title,Authors") to ImportIssue.AMBIGUOUS_ARCHIVE,
            zip("Digital.Content.Ownership/too-large.json" to "x".repeat(300_000)) to ImportIssue.TOO_LARGE,
            zip("Library/Library.csv" to "ASIN,Title,Authors").copyOf(30) to ImportIssue.INVALID_ARCHIVE,
        )
        fixtures.forEach { (archive, expected) ->
            val issue = try {
                LibraryFiles.parse(archive.inputStream(), cache.root)
                null
            } catch (failure: ImportReadException) {
                failure.issue
            }
            assertEquals(expected, issue)
            assertTrue(cache.root.listFiles().orEmpty().isEmpty())
        }
    }

    private fun kindle(asin: String, title: String, origin: String) =
        """{"resource":{"resourceType":"KindleEBook","ASIN":"$asin","Product Name":"$title"},
            "rights":[{"rightStatus":"Active","origin":{"originType":"$origin"},"acquiredDate":"2025-02-03T00:00:00Z"}]}"""

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().use { bytes ->
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        bytes.toByteArray()
    }
}
