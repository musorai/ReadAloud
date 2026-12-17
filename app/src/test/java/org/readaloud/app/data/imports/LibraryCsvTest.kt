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
        assertEquals(5, books.single().rating)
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
    fun templateRoundTripsAllMappedFields() = runTest {
        val file = LibraryCsv.parse(LibraryCsv.TEMPLATE.byteInputStream())
        val (books, rejected) = file.read(file.defaultMapping)

        assertEquals(ImportColumn.entries.size, file.defaultMapping.size)
        assertEquals("example-1", books.single().externalId)
        assertEquals("2025-03-01", books.single().finishedOn)
        assertTrue(rejected.isEmpty())
    }
}
