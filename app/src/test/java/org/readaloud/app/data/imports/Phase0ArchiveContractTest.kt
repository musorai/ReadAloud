// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Phase0ArchiveContractTest {
    @get:Rule val cache = TemporaryFolder()

    @Test
    fun archiveSkipsBadEntriesAndEnforcesDepthAndSize() = runTest {
        val parsed = LibraryFiles.parse(zip(
            "Digital.Content.Ownership/good.json" to kindle("B012345678", "Good"),
            "Digital.Content.Ownership/bad.json" to "{not-json",
        ).inputStream(), cache.root)
        val (books, rejected) = parsed.read(parsed.defaultMapping)
        assertEquals(listOf("Good"), books.map { it.title })
        assertEquals(1, rejected.size)

        val deep = buildString {
            repeat(17) { append('[') }
            repeat(17) { append(']') }
        }
        assertEquals(ImportIssue.INVALID_JSON, issue(zip("Digital.Content.Ownership/deep.json" to deep)))
        assertEquals(ImportIssue.TOO_LARGE, issue(zip(
            "Digital.Content.Ownership/large.json" to "x".repeat(256 * 1024 + 1),
        )))
    }

    @Test
    fun ambiguousArchiveIsRejectedAndSortingIsDeterministic() = runTest {
        assertEquals(ImportIssue.AMBIGUOUS_ARCHIVE, issue(zip(
            "Digital.Content.Ownership/one.json" to kindle("B012345678", "One"),
            "Library/Library.csv" to "ASIN,Title,Authors",
        )))
        val parsed = LibraryFiles.parse(zip(
            "Digital.Content.Ownership/z.json" to kindle("B012345678", "Zulu"),
            "Digital.Content.Ownership/a.json" to kindle("B012345679", "Alpha"),
        ).inputStream(), cache.root)
        assertEquals(listOf("Alpha", "Zulu"), parsed.read(parsed.defaultMapping).first.map { it.title })
    }

    private suspend fun issue(archive: ByteArray): ImportIssue? = try {
        LibraryFiles.parse(archive.inputStream(), cache.root)
        null
    } catch (failure: ImportReadException) {
        failure.issue
    }

    private fun kindle(asin: String, title: String) =
        """{"resource":{"resourceType":"KindleEBook","ASIN":"$asin","Product Name":"$title"},
            "rights":[{"rightStatus":"Active","origin":{"originType":"Purchase"},"acquiredDate":"2025-02-03"}]}"""

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().use { bytes ->
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        bytes.toByteArray()
    }
}
