// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

@Serializable
data class ImportedBook(
    val title: String,
    val author: String = "",
    val narrator: String = "",
    val externalId: String = "",
    val library: String = "",
    val format: String = "",
    val language: String = "",
    val series: String = "",
    val seriesPosition: String = "",
    val isbn: String = "",
    val status: String = "",
    val finishedOn: String = "",
    val addedOn: String = "",
    val updatedOn: String = "",
    val rating: Float? = null,
) {
    fun identity(): String = if (externalId.isNotEmpty()) {
        "id:$externalId"
    } else {
        // Title and author are used only within this import source and library.
        val normalized = listOf(title, author, format, language, isbn)
            .map { it.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ") }
        normalized.joinToString(prefix = "record:", separator = "") { "${it.length}:$it" }
    }
}

enum class ImportColumn(val token: String) {
    TITLE("title"), AUTHOR("author"), ID("id"), LIBRARY("library"), FORMAT("format"),
    LANGUAGE("language"), SERIES("series"), SERIES_POSITION("series_position"), ISBN("isbn"),
    STATUS("status"), FINISHED_ON("finished_on"), UPDATED_ON("updated_on"), RATING("rating"), ADDED_ON("added_on"), NARRATOR("narrator"),
}

enum class ImportIssue { INVALID_CSV, INVALID_JSON, INVALID_ARCHIVE, AMBIGUOUS_ARCHIVE, TOO_LARGE, MISSING_COLUMNS, MISSING_IDENTITY, INVALID_FIELDS }

class ImportReadException(val issue: ImportIssue) : Exception(issue.name)

data class RejectedImportRow(val number: Int, val issue: ImportIssue)

data class ParsedLibraryFile(
    val headers: List<String>,
    val rows: List<List<String>>,
    val format: LibraryFileFormat = LibraryFileFormat.CSV,
) {
    val defaultMapping: Map<ImportColumn, Int> get() = ImportColumn.entries.mapNotNull { field ->
        val headings = importHeadings[field].orEmpty()
        headers.indexOfFirst { it.lowercase(Locale.ROOT) in headings }.takeIf { it >= 0 }?.let { field to it }
    }.toMap()

    fun read(mapping: Map<ImportColumn, Int>): Pair<List<ImportedBook>, List<RejectedImportRow>> {
        val accepted = ArrayList<ImportedBook>()
        val rejected = ArrayList<RejectedImportRow>()
        rows.forEachIndexed { index, row ->
            fun field(column: ImportColumn): String = mapping[column]?.let(row::getOrNull).orEmpty().trim()
            val title = field(ImportColumn.TITLE)
            val author = field(ImportColumn.AUTHOR)
            val rawIsbn = unwrapSpreadsheetValue(field(ImportColumn.ISBN))
            val isbn = normalizeIsbn(rawIsbn)
            val id = unwrapSpreadsheetValue(field(ImportColumn.ID)).ifEmpty {
                rawIsbn.takeIf { it.isNotEmpty() && isbn.isEmpty() }.orEmpty()
            }
            val goodreads = format == LibraryFileFormat.GOODREADS
            val rating = field(ImportColumn.RATING)
            val ratingValue = rating.toFloatOrNull()
            fun date(column: ImportColumn): String = field(column).let { if (goodreads) it.replace('/', '-') else it }
            val finished = date(ImportColumn.FINISHED_ON)
            val added = date(ImportColumn.ADDED_ON)
            val updated = date(ImportColumn.UPDATED_ON)
            val issue = when {
                row.size != headers.size -> ImportIssue.INVALID_FIELDS
                title.isEmpty() || (author.isEmpty() && id.isEmpty()) -> ImportIssue.MISSING_IDENTITY
                rating.isNotEmpty() && (ratingValue == null || ratingValue < 0f || ratingValue > 5f ||
                    ratingValue % 0.25f != 0f) -> ImportIssue.INVALID_FIELDS
                !validDate(finished) || !validDate(added) || !validDate(updated) -> ImportIssue.INVALID_FIELDS
                else -> null
            }
            if (issue != null) {
                rejected += RejectedImportRow(index + 2, issue)
            } else {
                accepted += ImportedBook(
                    title = title, author = author, narrator = field(ImportColumn.NARRATOR),
                    externalId = id, library = field(ImportColumn.LIBRARY),
                    format = field(ImportColumn.FORMAT), language = field(ImportColumn.LANGUAGE),
                    series = field(ImportColumn.SERIES), seriesPosition = field(ImportColumn.SERIES_POSITION),
                    isbn = isbn,
                    status = field(ImportColumn.STATUS),
                    finishedOn = finished, addedOn = added, updatedOn = updated,
                    rating = ratingValue?.takeIf { it > 0f },
                )
            }
        }
        return accepted to rejected
    }

    private fun validDate(value: String): Boolean = value.isEmpty() || value.length == 10 && try {
        LocalDate.parse(value)
        true
    } catch (_: DateTimeParseException) {
        false
    }
}

private val importHeadings = mapOf(
    ImportColumn.TITLE to setOf("title"),
    ImportColumn.AUTHOR to setOf("author", "authors"),
    ImportColumn.ID to setOf("id", "book id"),
    ImportColumn.FORMAT to setOf("format", "binding"),
    ImportColumn.ISBN to setOf("isbn", "isbn10", "isbn13", "isbn/uid"),
    ImportColumn.STATUS to setOf("status", "read status", "exclusive shelf"),
    ImportColumn.RATING to setOf("rating", "my rating", "star rating"),
    ImportColumn.FINISHED_ON to setOf("finished_on", "date read", "last date read"),
    ImportColumn.ADDED_ON to setOf("added_on", "date added"),
    ImportColumn.UPDATED_ON to setOf("updated_on", "date updated", "last updated"),
    ImportColumn.LIBRARY to setOf("library"),
    ImportColumn.LANGUAGE to setOf("language"),
    ImportColumn.SERIES to setOf("series"),
    ImportColumn.SERIES_POSITION to setOf("series_position"),
    ImportColumn.NARRATOR to setOf("narrator"),
)

private fun unwrapSpreadsheetValue(value: String): String =
    if (value.length >= 3 && value.startsWith("=\"")) {
        value.substring(2).removeSuffix("\"")
    } else value

private fun normalizeIsbn(value: String): String {
    val candidate = value.filterNot { it == '-' || it == ' ' }.uppercase(Locale.ROOT)
    if (candidate.length == 10 && candidate.take(9).all(Char::isDigit) &&
        (candidate.last().isDigit() || candidate.last() == 'X')
    ) {
        val checksum = candidate.mapIndexed { index, char ->
            (10 - index) * if (char == 'X') 10 else char.digitToInt()
        }.sum()
        if (checksum % 11 == 0) {
            val root = "978${candidate.dropLast(1)}"
            val sum = root.mapIndexed { index, char -> char.digitToInt() * if (index % 2 == 0) 1 else 3 }.sum()
            return root + ((10 - sum % 10) % 10).toString()
        }
    }
    if (candidate.length == 13 && candidate.all(Char::isDigit)) {
        val checksum = candidate.mapIndexed { index, char ->
            char.digitToInt() * if (index % 2 == 0) 1 else 3
        }.sum()
        if (checksum % 10 == 0) return candidate
    }
    return ""
}


object LibraryCsv {
    const val TEMPLATE = "title,author,id,library,format,language,series,series_position,isbn,status,finished_on,updated_on,rating,added_on,narrator\n" +
        "The Glass Observatory,Mira Vale,example-1,Personal,ebook,en,Observatory,1,,finished,2025-03-01,2025-03-02,5,2025-01-01,\n"

    private enum class FieldState { START, TEXT, QUOTED, CLOSED }

    suspend fun parse(input: InputStream): ParsedLibraryFile {
        val context = currentCoroutineContext()
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader = BufferedReader(InputStreamReader(input, decoder))
        val records = ArrayList<List<String>>()
        val record = ArrayList<String>()
        val field = StringBuilder()
        var state = FieldState.START
        var total = 0
        var afterCr = false
        fun endField() {
            if (record.size >= 128) throw ImportReadException(ImportIssue.TOO_LARGE)
            record += field.toString()
            field.setLength(0)
            state = FieldState.START
        }
        fun endRecord() {
            endField()
            if (record.any { it.isNotBlank() }) {
                if (records.size >= 10_001) throw ImportReadException(ImportIssue.TOO_LARGE)
                records += record.toList()
            }
            record.clear()
        }

        while (true) {
            if (total % 4096 == 0) context.ensureActive()
            val value = reader.read()
            if (value < 0) break
            if (++total > 4 * 1024 * 1024 || field.length > 32_768) {
                throw ImportReadException(ImportIssue.TOO_LARGE)
            }
            val char = value.toChar()
            if (char == '\u0000') throw ImportReadException(ImportIssue.INVALID_CSV)
            if (total == 1 && char == '\uFEFF') continue
            if (afterCr && char == '\n') {
                afterCr = false
                continue
            }
            afterCr = false
            if (state == FieldState.QUOTED) {
                if (char == '"') state = FieldState.CLOSED else field.append(char)
                continue
            }
            when (char) {
                ',' -> endField()
                '\r', '\n' -> {
                    endRecord()
                    afterCr = char == '\r'
                }
                '"' -> when (state) {
                    FieldState.START -> state = FieldState.QUOTED
                    FieldState.CLOSED -> {
                        field.append('"')
                        state = FieldState.QUOTED
                    }
                    FieldState.TEXT -> if (field.length == 1 && field[0] == '=') {
                        field.append('"')
                        state = FieldState.QUOTED
                    } else throw ImportReadException(ImportIssue.INVALID_CSV)
                    else -> throw ImportReadException(ImportIssue.INVALID_CSV)
                }
                else -> {
                    if (state == FieldState.CLOSED || char == '\u0000') throw ImportReadException(ImportIssue.INVALID_CSV)
                    field.append(char)
                    state = FieldState.TEXT
                }
            }
        }
        if (state == FieldState.QUOTED) throw ImportReadException(ImportIssue.INVALID_CSV)
        if (record.isNotEmpty() || field.isNotEmpty() || state == FieldState.CLOSED) endRecord()
        val headers = records.firstOrNull()?.map(String::trim)
            ?: throw ImportReadException(ImportIssue.MISSING_COLUMNS)
        if (headers.size < 2 || headers.any(String::isBlank) ||
            headers.map { it.lowercase(Locale.ROOT) }.toSet().size != headers.size
        ) throw ImportReadException(ImportIssue.MISSING_COLUMNS)
        return ParsedLibraryFile(headers, records.drop(1))
    }
}
