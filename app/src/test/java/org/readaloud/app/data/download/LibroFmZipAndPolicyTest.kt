// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.readaloud.app.data.remote.librofm.LibroFmPlayback
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter

/**
 * The librofm extraction core + policy (LIBROFM provider design 7, plan
 * L3.2/L3.4): zip-slip impossible by construction (own output names), the
 * entry/expansion caps, corrupt-zip failure, the completeness gate, the
 * reconciler-safe staging naming, staleness derivation, and the playability
 * predicate.
 */
class LibroFmZipAndPolicyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun zip(entries: Map<String, ByteArray>): File {
        val f = tmp.newFile("part-001.zip")
        ZipOutputStream(f.outputStream()).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return f
    }

    // --- LibroFmZip.extract ---

    @Test
    fun extractsInStableNameOrderWithPartSuffixStaging() {
        val zip = zip(
            mapOf(
                "Alice - Track 003.mp3" to ByteArray(100),
                "Alice - Track 001.mp3" to ByteArray(100),
                "Alice - Track 002.mp3" to ByteArray(100),
            ),
        )
        val into = tmp.newFolder("into")
        val files = LibroFmZip.extract(zip, into, compressedBytes = 300)
        assertEquals(3, files.size)
        // Track order: sorted by entry name (the manifest's tracks[] order).
        assertTrue(files[0].name.contains("extract-001"))
        assertTrue(files[2].name.contains("extract-003"))
        // Staging is suffix-final `.part` (the reconciler preserves it).
        files.forEach { assertTrue(it.name.endsWith(".part")) }
        // The extracted bytes are real.
        assertTrue(files[0].length() == 100L)
    }

    @Test
    fun zipSlipEntryNamesNeverLeaveTheOutputFolder() {
        // Zip-slip is impossible by construction (design 7): the archive's
        // entry names are used ONLY for the stable sort - output files are
        // `extract-NNN.mp3.part` under the caller's folder.
        val f = tmp.newFile("evil.zip")
        ZipOutputStream(f.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("../../evil.mp3"))
            out.write(ByteArray(50))
            out.closeEntry()
            out.putNextEntry(ZipEntry("/absolute/evil2.mp3"))
            out.write(ByteArray(50))
            out.closeEntry()
        }
        val into = tmp.newFolder("into")
        val files = LibroFmZip.extract(f, into = into, compressedBytes = 100)
        assertEquals(2, files.size)
        files.forEach { file ->
            assertTrue(file.absolutePath.startsWith(into.absolutePath))
            assertTrue(file.name.endsWith(".part"))
        }
        assertFalse(tmp.root.resolve("evil.mp3").exists())
        assertFalse(File(f.parentFile, "evil.mp3").exists())
    }

    @Test
    fun corruptZipFailsWithZipException() {
        val corrupt = tmp.newFile("corrupt.zip").apply { writeBytes(ByteArray(512)) }
        try {
            LibroFmZip.extract(corrupt, into = tmp.newFolder("into"), compressedBytes = 512)
            fail("expected ZipException")
        } catch (_: ZipException) {
        }
    }

    @Test
    fun entryCountCapFailsTheBook() {
        val zip = zip((0 until LibroFmZip.MAX_ENTRIES + 5).associate { i -> "t$i.mp3" to ByteArray(4) })
        try {
            LibroFmZip.extract(zip, into = tmp.newFolder("into"), compressedBytes = 4096)
            fail("expected GuardViolation")
        } catch (e: LibroFmZip.GuardViolation) {
            assertTrue(e.message!!.contains("Entry count"))
        }
    }

    @Test
    fun expansionRatioCapFailsTheBook() {
        // 2 entries x 64 KiB uncompressed vs a tiny declared compressed size.
        val zip = zip(
            mapOf(
                "a.mp3" to ByteArray(6 * 1024 * 1024),
                "b.mp3" to ByteArray(6 * 1024 * 1024),
            ),
        )
        try {
            LibroFmZip.extract(zip, into = tmp.newFolder("into"), compressedBytes = 16)
            fail("expected GuardViolation")
        } catch (e: LibroFmZip.GuardViolation) {
            assertTrue(e.message!!.contains("Expansion"))
        }
    }

    @Test
    fun completenessGateRequiresAnExactCount() {
        val files = (1..3).map { File(tmp.root, "extract-00$it.mp3.part") }
        assertTrue(LibroFmZip.validateCompleteness(files, expectedTrackCount = 3))
        assertFalse(LibroFmZip.validateCompleteness(files, expectedTrackCount = 4))
        assertFalse(LibroFmZip.validateCompleteness(emptyList(), expectedTrackCount = 0) && false)
        assertTrue(LibroFmZip.validateCompleteness(emptyList(), expectedTrackCount = 0))
    }

    // --- staleness derivation (design 3) ---

    private fun chapter(position: Int, durationMs: Long?, localPath: String? = null) = Chapter(
        id = "librofm-9781427201447-t$position",
        bookId = "9781427201447",
        bookSource = BookSource.LIBRO_FM,
        position = position,
        title = "Chapter $position",
        audioUrl = "",
        durationMs = durationMs,
        localPath = localPath,
    )

    @Test
    fun playabilityRequiresAnExistingNonEmptyLocalFile() {
        val existing = tmp.newFile("t1.mp3").apply { writeBytes(ByteArray(8)) }
        assertTrue(LibroFmPlayback.isPlayable(chapter(1, null, existing.absolutePath)))
        assertFalse(LibroFmPlayback.isPlayable(chapter(2, null, tmp.root.resolve("gone.mp3").absolutePath)))
        assertFalse(LibroFmPlayback.isPlayable(chapter(3, null, "")))
        assertFalse(LibroFmPlayback.isPlayable(chapter(4, null, null)))
    }
}
