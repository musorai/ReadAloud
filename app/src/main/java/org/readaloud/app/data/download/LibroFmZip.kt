// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import java.io.File
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * The libro.fm ZIP extraction core (LIBROFM provider design 7, plan L3.2) -
 * the pure, JVM-testable file layer of [LibroFmDownloadWorker]. Network,
 * Room and WorkManager stay in the worker; this object owns the guards:
 *
 * - **Zip-slip is impossible by construction**: entries are read as streams
 *   and written under OUR names (`extract-NNN.mp3.part`) - the archive's
 *   entry names are used only for the stable sort (L0.4: entries are 1:1
 *   ordered with `manifest.tracks[]`, all `.mp3`).
 * - **Guards** (design 7 step 4): entry-count cap, expansion-ratio cap,
 *   corrupt-archive failure - every violation fails the BOOK cleanly.
 * - **Staging names are suffix-final `.part`** (the reconciler preserves
 *   exactly `endsWith(".part")`; rev 2's `.part.zip` ordering was falsified
 *   by the plan review) - extracted files stay `.part` until the worker's
 *   completeness gate passes and the caller renames them to the final
 *   chapter-id stems.
 */
object LibroFmZip {

    /** Guards (fixture-pinned constants; design 7 step 4). */
    const val MAX_ENTRIES = 400
    const val MAX_EXPANSION_RATIO = 4 // uncompressed <= ratio * compressed
    const val MAX_EXPANSION_SLACK_BYTES = 8L * 1024L * 1024L // + 8 MiB slack

    /**
     * Extracts [zipFile] into [into] as `extract-NNN.mp3.part` files, ordered
     * by entry name (the store's `Track NNN.mp3` order = the manifest's
     * `tracks[]` order - L0.4 evidence). Returns the extracted files in
     * track order.
     *
     * @throws ZipException on a corrupt archive
     * @throws GuardViolation on the entry-count or expansion-ratio caps
     */
    fun extract(zipFile: File, into: File, compressedBytes: Long): List<File> {
        if (!zipFile.exists() || zipFile.length() == 0L) {
            throw ZipException("Corrupt or missing zip part: ${zipFile.name}")
        }
        val zip = try {
            ZipFile(zipFile)
        } catch (e: ZipException) {
            throw e
        } catch (e: Exception) {
            throw ZipException("Corrupt zip part ${zipFile.name}: ${e.message}")
        }
        into.mkdirs()
        zip.use { archive ->
            val entries = archive.entries().asSequence().filter { !it.isDirectory }.toList()
            if (entries.size > MAX_ENTRIES) {
                throw GuardViolation("Entry count ${entries.size} exceeds the cap $MAX_ENTRIES")
            }
            val uncompressedTotal = entries.sumOf { it.size }
            val budget = compressedBytes * MAX_EXPANSION_RATIO + MAX_EXPANSION_SLACK_BYTES
            if (uncompressedTotal > budget) {
                throw GuardViolation(
                    "Expansion ${uncompressedTotal / (1 shl 20)} MiB exceeds the budget " +
                        "${budget / (1 shl 20)} MiB",
                )
            }
            val files = mutableListOf<File>()
            entries
                .sortedWith(compareBy({ it.name }, { it.hashCode() }))
                .forEachIndexed { index, entry ->
                    val out = File(into, "extract-%03d.mp3.part".format(index + 1))
                    archive.getInputStream(entry).use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                    files.add(out)
                }
            if (files.isEmpty()) {
                throw ZipException("Empty zip part: ${zipFile.name}")
            }
            return files
        }
    }

    /** The guard-violation failure (a book-level failure, never a crash). */
    class GuardViolation(message: String) : Exception(message)

    /**
     * Validates the extracted set against the manifest's track list
     * (the completeness gate, design 7 step 4): the counts must match
     * exactly - missing/extra tracks fail the book before anything commits.
     */
    fun validateCompleteness(extracted: List<File>, expectedTrackCount: Int): Boolean =
        extracted.size == expectedTrackCount
}
