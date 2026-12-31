// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Reads only known library metadata entries from the original disclosure ZIP. */
internal object AmazonLibraryArchive {
    private const val MAX_ARCHIVE = 160 * 1024 * 1024L
    private const val MAX_ENTRY = 4 * 1024 * 1024
    private const val MAX_KINDLE_TOTAL = 32 * 1024 * 1024L
    private val asin = Regex("[A-Z0-9]{10}")
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    suspend fun parse(input: InputStream, cacheDir: File): ParsedLibraryFile {
        val staged = File.createTempFile("library-import-", ".zip", cacheDir)
        try {
            val coroutine = currentCoroutineContext()
            staged.outputStream().use { target ->
                val buffer = ByteArray(16_384)
                var size = 0L
                while (true) {
                    coroutine.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    size += count
                    if (size > MAX_ARCHIVE) throw ImportReadException(ImportIssue.TOO_LARGE)
                    target.write(buffer, 0, count)
                }
            }
            return ZipFile(staged).use { archive ->
                if (archive.size() > 32_000) throw ImportReadException(ImportIssue.TOO_LARGE)
                val entries = archive.entries().asSequence().filterNot { it.isDirectory }.toList()
                if (entries.any { it.name.startsWith('/') || '\\' in it.name || ".." in it.name.split('/') }) {
                    throw ImportReadException(ImportIssue.INVALID_ARCHIVE)
                }
                val kindle = entries.filter {
                    val path = it.name.split('/')
                    path.size >= 2 && path[path.lastIndex - 1] == "Digital.Content.Ownership" &&
                        path.last().endsWith(".json", ignoreCase = true)
                }
                val audible = entries.filter {
                    val path = it.name.split('/')
                    path.last().equals("Library.csv", ignoreCase = true) &&
                        path.dropLast(1).any { folder ->
                            folder.equals("Library", ignoreCase = true) || folder.contains("Audible", ignoreCase = true)
                        }
                }
                if (audible.size > 1 || kindle.isNotEmpty() && audible.isNotEmpty()) {
                    throw ImportReadException(ImportIssue.AMBIGUOUS_ARCHIVE)
                }
                when {
                    kindle.isNotEmpty() -> readKindle(
                        archive, kindle, entries.filter { it.name.substringAfterLast('/') == "UserUniqueTitlesCompleted.csv" },
                    )
                    audible.isNotEmpty() -> readAudible(archive, audible.single())
                    else -> throw ImportReadException(ImportIssue.INVALID_ARCHIVE)
                }
            }
        } catch (_: ZipException) {
            throw ImportReadException(ImportIssue.INVALID_ARCHIVE)
        } finally {
            staged.delete()
        }
    }

    private suspend fun readKindle(
        archive: ZipFile,
        entries: List<ZipEntry>,
        completionEntries: List<ZipEntry>,
    ): ParsedLibraryFile {
        if (completionEntries.size > 1) throw ImportReadException(ImportIssue.AMBIGUOUS_ARCHIVE)
        val finished = completionEntries.singleOrNull()?.let { entry ->
            val csv = LibraryCsv.parse(readEntry(archive, entry, MAX_ENTRY).inputStream())
            val id = csv.headers.indexOfFirst { it.equals("ASIN", ignoreCase = true) }
            csv.rows.mapNotNull { it.getOrNull(id)?.trim()?.takeIf(asin::matches) }.toSet()
        }.orEmpty()
        var total = 0L
        val rows = mutableListOf<List<String>>()
        for (entry in entries.sortedBy { it.name }) {
            val bytes = readEntry(archive, entry, 256 * 1024)
            total += bytes.size
            if (total > MAX_KINDLE_TOTAL) throw ImportReadException(ImportIssue.TOO_LARGE)
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
            checkArchiveJsonDepth(text, 16)
            val item = try {
                json.parseToJsonElement(text) as? JsonObject
            } catch (_: SerializationException) {
                null
            }
            if (item == null) {
                // Preserve a per-entry warning count through the existing rejected-row summary.
                rows.add(emptyList())
                continue
            }
            val resource = item["resource"] as? JsonObject ?: throw ImportReadException(ImportIssue.INVALID_ARCHIVE)
            if (resource.string("resourceType") != "KindleEBook") continue
            val rights = item["rights"] as? JsonArray ?: throw ImportReadException(ImportIssue.INVALID_ARCHIVE)
            val purchased = rights.filterIsInstance<JsonObject>().filter {
                it.string("rightStatus") == "Active" &&
                    (it["origin"] as? JsonObject)?.string("originType") == "Purchase"
            }
            if (purchased.isEmpty()) continue
            val id = resource.string("ASIN")
            val title = resource.string("Product Name")
            val acquired = purchased.map { isoDate(it.string("acquiredDate")) }
                .filter(String::isNotEmpty).minOrNull().orEmpty()
            rows += if (asin.matches(id)) {
                listOf(title, resource.string("Author"), id, "ebook", acquired, if (id in finished) "finished" else "")
            } else emptyList()
            if (rows.size > 10_000) throw ImportReadException(ImportIssue.TOO_LARGE)
        }
        return ParsedLibraryFile(listOf("title", "author", "id", "format", "added_on", "status"), rows, LibraryFileFormat.KINDLE)
    }

    private suspend fun readAudible(archive: ZipFile, entry: ZipEntry): ParsedLibraryFile {
        val csv = LibraryCsv.parse(readEntry(archive, entry, MAX_ENTRY).inputStream())
        val headings = csv.headers.map { it.lowercase(Locale.ROOT) }
        val id = headings.indexOf("asin")
        val title = headings.indexOfFirst { it == "title" || it == "product name" }
        val author = headings.indexOfFirst { it == "authors" || it == "author" }
        if (id < 0 || title < 0 || author < 0) throw ImportReadException(ImportIssue.INVALID_ARCHIVE)
        val series = headings.indexOfFirst { it == "series" || it == "series name" }
        val narrator = headings.indexOfFirst { it == "narrator" || it == "narrators" }
        val added = headings.indexOf("purchase date")
        val finished = headings.indexOfFirst { it == "is finished" || it == "finished" }
        val rows = csv.rows.map { row ->
            fun cell(index: Int): String = row.getOrNull(index).orEmpty().trim()
            if (row.size != headings.size || !asin.matches(cell(id))) return@map emptyList()
            val status = if (cell(finished).lowercase(Locale.ROOT) in setOf("yes", "true", "finished")) "finished" else ""
            listOf(
                cell(title), cell(author), cell(id),
                "audiobook", cell(series), cell(narrator), isoDate(cell(added)), status,
            )
        }
        return ParsedLibraryFile(
            listOf("title", "author", "id", "format", "series", "narrator", "added_on", "status"),
            rows, LibraryFileFormat.AUDIBLE,
        )
    }

    private suspend fun readEntry(archive: ZipFile, entry: ZipEntry, maxBytes: Int): ByteArray {
        val coroutine = currentCoroutineContext()
        if (entry.size !in 0..maxBytes.toLong()) throw ImportReadException(ImportIssue.TOO_LARGE)
        val result = ByteArrayOutputStream(entry.size.toInt())
        archive.getInputStream(entry).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                coroutine.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (result.size() + count > maxBytes) throw ImportReadException(ImportIssue.TOO_LARGE)
                result.write(buffer, 0, count)
            }
        }
        val bytes = result.toByteArray()
        val crc = CRC32().apply { update(bytes) }
        if (bytes.size.toLong() != entry.size || crc.value != entry.crc) {
            throw ImportReadException(ImportIssue.INVALID_ARCHIVE)
        }
        return bytes
    }

    private fun checkArchiveJsonDepth(text: String, limit: Int) {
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
        // The lenient parser below diagnoses malformed structure per entry.
    }

    private fun JsonObject.string(field: String) = (get(field) as? JsonPrimitive)?.content.orEmpty()

    private fun isoDate(value: String): String = try {
        LocalDate.parse(value.take(10)).toString()
    } catch (_: DateTimeParseException) {
        ""
    }
}
