// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class LibraryFileFormat { CSV, JSON, GOODREADS, KINDLE, AUDIBLE }

object LibraryFiles {
    const val JSON_TEMPLATE = """[
  {
    "title": "The Glass Observatory",
    "author": "Mira Vale",
    "id": "example-1",
    "library": "Personal",
    "format": "ebook",
    "language": "en",
    "series": "Observatory",
    "series_position": "1",
    "status": "finished",
    "finished_on": "2025-03-01",
    "added_on": "2025-01-01",
    "updated_on": "2025-03-02",
    "rating": 5
  }
]
"""

    suspend fun parse(input: InputStream, cacheDir: File? = null): ParsedLibraryFile {
        val stream = BufferedInputStream(input)
        stream.mark(4096)
        val signature = List(4) { stream.read() }
        stream.reset()
        if (signature == listOf(80, 75, 3, 4) || signature == listOf(80, 75, 5, 6)) {
            return AmazonLibraryArchive.parse(stream, cacheDir ?: throw ImportReadException(ImportIssue.INVALID_ARCHIVE))
        }
        var first = stream.read()
        if (first == 0xef) {
            if (stream.read() != 0xbb || stream.read() != 0xbf) throw ImportReadException(ImportIssue.INVALID_CSV)
            first = stream.read()
        }
        var whitespace = 0
        while (first == 32 || first == 9 || first == 10 || first == 13) {
            if (++whitespace >= 4000) throw ImportReadException(ImportIssue.MISSING_COLUMNS)
            first = stream.read()
        }
        stream.reset()
        if (first == '['.code || first == '{'.code) return parseJson(stream)
        val csv = LibraryCsv.parse(stream)
        val goodreadsSignature = setOf("book id", "title", "author", "my rating", "exclusive shelf", "date read")
        return if (csv.headers.map { it.lowercase(java.util.Locale.ROOT) }.containsAll(goodreadsSignature)) {
            csv.copy(format = LibraryFileFormat.GOODREADS)
        } else csv
    }

    private suspend fun parseJson(input: InputStream): ParsedLibraryFile {
        val context = currentCoroutineContext()
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            context.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (bytes.size() + count > 4 * 1024 * 1024) throw ImportReadException(ImportIssue.TOO_LARGE)
            bytes.write(buffer, 0, count)
        }
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes.toByteArray())).toString().removePrefix("\uFEFF")

        checkJsonDepth(text, 2)
        val array = try {
            Json.parseToJsonElement(text) as? JsonArray
        } catch (_: SerializationException) {
            null
        } ?: throw ImportReadException(ImportIssue.INVALID_JSON)
        if (array.size > 10_000) throw ImportReadException(ImportIssue.TOO_LARGE)
        val rows = array.map { it as? JsonObject ?: throw ImportReadException(ImportIssue.INVALID_JSON) }
        val headers = rows.flatMap { it.keys }.distinct()
        if (headers.size > 128) throw ImportReadException(ImportIssue.TOO_LARGE)
        if (headers.size < 2 || headers.any(String::isBlank) ||
            headers.map { it.lowercase(java.util.Locale.ROOT) }.toSet().size != headers.size
        ) throw ImportReadException(ImportIssue.MISSING_COLUMNS)
        val data = rows.map { record ->
            context.ensureActive()
            headers.map { name ->
                when (val value = record[name]) {
                    null, JsonNull -> ""
                    is JsonPrimitive -> value.content
                    else -> throw ImportReadException(ImportIssue.INVALID_JSON)
                }
            }
        }
        return ParsedLibraryFile(headers, data, LibraryFileFormat.JSON)
    }
}


internal fun checkJsonDepth(text: String, limit: Int) {
    // Reject nested data before passing it to the general JSON decoder.
    var depth = 0
    var quoted = false
    var escaped = false
    text.forEach { char ->
        if (quoted) {
            when {
                escaped -> escaped = false
                char == '\\' -> escaped = true
                char == '"' -> quoted = false
            }
        } else when (char) {
            '"' -> quoted = true
            '[', '{' -> if (++depth > limit) throw ImportReadException(ImportIssue.INVALID_JSON)
            ']', '}' -> depth--
        }
    }
    if (quoted || depth != 0) throw ImportReadException(ImportIssue.INVALID_JSON)
}
