// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCsvTest {
    @Test
    fun readsUtf8QuotedFieldsAndEmbeddedNewlines() = runTest {
        val file = LibraryCsv.parse(
            "\uFEFFtitle,author,rating\r\n\"Подъём, том 1\",\"Имя \"\"Перо\"\"\r\nФамилия\",5\r\n".byteInputStream(),
        )
        val (books, rejected) = file.read(file.defaultMapping)

        assertEquals("Подъём, том 1", books.single().title)
        assertEquals("Имя \"Перо\"\r\nФамилия", books.single().author)
        assertEquals(5f, books.single().rating)
        assertTrue(rejected.isEmpty())
    }

    @Test
    fun remapsCustomHeadersAndReportsInvalidRowsWithoutRewritingThem() = runTest {
        val file = LibraryCsv.parse("Name,Writer,Stars\nOne,Author,6\nTwo,,5\nThree,Writer,4".byteInputStream())
        val (books, rejected) = file.read(mapOf(ImportColumn.TITLE to 0, ImportColumn.AUTHOR to 1, ImportColumn.RATING to 2))

        assertEquals(listOf("Three"), books.map { it.title })
        assertEquals(
            listOf(
                RejectedImportRow(2, ImportIssue.INVALID_FIELDS),
                RejectedImportRow(3, ImportIssue.MISSING_IDENTITY),
            ),
            rejected,
        )
    }

    @Test
    fun rejectsTruncatedQuotesAndAmbiguousHeaders() = runTest {
        suspend fun issue(text: String): ImportIssue? = try {
            LibraryCsv.parse(text.byteInputStream())
            null
        } catch (e: ImportReadException) {
            e.issue
        }
        assertEquals(ImportIssue.INVALID_CSV, issue("title,author\n\"truncated"))
        assertEquals(ImportIssue.MISSING_COLUMNS, issue("title,Title\na,b"))
    }

    @Test
    fun quarterRatingsAndZeroUnratedSurviveParse() = runTest {
        val file = LibraryCsv.parse(
            "title,author,rating\nQuarter,A,3.25\nZero,A,0\nBlank,A,\nInvalid,A,3.2\nHigh,A,5.25".byteInputStream(),
        )
        val (books, rejected) = file.read(file.defaultMapping)

        assertEquals(listOf("Quarter", "Zero", "Blank"), books.map { it.title })
        assertEquals(listOf(3.25f, null, null), books.map { it.rating })
        assertEquals(listOf(5, 6), rejected.map { it.number })
        assertTrue(rejected.all { it.issue == ImportIssue.INVALID_FIELDS })
    }

    @Test
    fun isbnAliasesChecksumsAndSpreadsheetUnwrap() = runTest {
        val file = LibraryCsv.parse(
            ("Title,Author,ISBN/UID,Read Status,Star Rating,Last Date Read\n" +
                "Ten,A,=\"0141439513\",read,3.75,2025-03-01\n" +
                "Thirteen,A,9780141439518,read,4,2025-03-02\n" +
                "Asin,A,B012345678,to-read,0,\n" +
                "Uid,A,storygraph-42,currently-reading,3.25,\n" +
                "BadChecksum,A,0141439514,read,0,").byteInputStream(),
        )
        val (books, rejected) = file.read(file.defaultMapping)

        assertTrue(rejected.isEmpty())
        assertEquals(listOf("", "", "B012345678", "storygraph-42", "0141439514"), books.map { it.externalId })
        assertEquals(listOf("9780141439518", "9780141439518", "", "", ""), books.map { it.isbn })
        assertEquals(listOf("read", "read", "to-read", "currently-reading", "read"), books.map { it.status })
        assertEquals(listOf(3.75f, 4f, null, 3.25f, null), books.map { it.rating })
        assertEquals(listOf("2025-03-01", "2025-03-02", "", "", ""), books.map { it.finishedOn })
    }

    @Test
    fun templateRoundTripsAllMappedFields() = runTest {
        val file = LibraryCsv.parse(LibraryCsv.TEMPLATE.byteInputStream())
        val (books, rejected) = file.read(file.defaultMapping)

        assertEquals(ImportColumn.entries.size, file.defaultMapping.size)
        assertEquals("example-1", books.single().externalId)
        assertEquals("2025-03-01", books.single().finishedOn)
        assertTrue(rejected.isEmpty())
    }
}
