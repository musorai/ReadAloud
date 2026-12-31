// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * F9.1 (S2, B13): the backup rules exclude the downloaded audio, the copy
 * staging area and the secrets DataStore file - from BOTH the API 31+
 * extraction rules (cloud backup AND device transfer) and the API 29-30
 * full-backup content - and exclude nothing else. The manifest wires both
 * resources.
 *
 * A restored device's download rows are repaired by the F4.6
 * DownloadReconciler, which is exactly why these excludes are safe: the rows
 * say "downloaded" while the files are gone, and the reconciler clears those
 * flags at app start.
 */
class BackupRulesTest {

    /** What must be excluded, in the file domain (internal filesDir). */
    private val expectedExcludes = setOf(
        "downloads/",
        "copy-staging/",
        "datastore/secrets.preferences_pb",
        "datastore/secrets.preferences_pb.tmp",
        "textbooks/",
        "library_imports/",
        "reader_cache/",
        "tts_cache/",
        "stream_cache/",
        "cues/",
        "db_safety/",
        "asr_index/",
        "asr_models/",
    )

    /** Settings and the updates baseline must stay backed up. */
    private val mustStayIncluded = setOf(
        "datastore/settings.preferences_pb",
        "datastore/update_prefs.preferences_pb",
    )

    private fun parse(path: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path)).documentElement

    private fun excludedPaths(element: Element): Map<String, String> =
        (0 until element.childNodes.length)
            .map { element.childNodes.item(it) }
            .filterIsInstance<Element>()
            .filter { it.tagName == "exclude" || it.tagName == "include" || it.tagName == "uninstall" }
            .associate { it.getAttribute("path") to it.tagName }

    @Test
    fun dataExtractionRulesExcludeSecretsAndDownloadsInBothSections() {
        val root = parse("src/main/res/xml/data_extraction_rules.xml")
        assertEquals("data-extraction-rules", root.tagName)

        val sections = (0 until root.childNodes.length)
            .map { root.childNodes.item(it) }
            .filterIsInstance<Element>()
            .filter { it.tagName == "cloud-backup" || it.tagName == "device-transfer" }
        assertEquals(
            "both transfer kinds must be configured",
            setOf("cloud-backup", "device-transfer"),
            sections.map { it.tagName }.toSet(),
        )

        for (section in sections) {
            val entries = excludedPaths(section)
            assertEquals(
                "section ${section.tagName} must exclude exactly the downloads, staging and secrets entries",
                expectedExcludes,
                entries.keys,
            )
            assertTrue(
                "every exclusion is a plain exclude",
                entries.values.all { it == "exclude" },
            )
            assertTrue(
                "settings and the updates baseline stay backed up",
                mustStayIncluded.intersect(entries.keys).isEmpty(),
            )
        }
    }

    @Test
    fun fullBackupContentExcludesSecretsAndDownloads() {
        val root = parse("src/main/res/xml/full_backup_content.xml")
        assertEquals("full-backup-content", root.tagName)

        val entries = excludedPaths(root)
        assertEquals(
            "the API 29-30 backup must exclude exactly the downloads, staging and secrets entries",
            expectedExcludes,
            entries.keys,
        )
        assertTrue(
            "every exclusion is a plain exclude",
            entries.values.all { it == "exclude" },
        )
        assertTrue(
            "settings and the updates baseline stay backed up",
            mustStayIncluded.intersect(entries.keys).isEmpty(),
        )
    }

    @Test
    fun manifestWiresBothRuleResourcesAndKeepsBackupEnabled() {
        val manifest = parse("src/main/AndroidManifest.xml")
        val application = (0 until manifest.childNodes.length)
            .map { manifest.childNodes.item(it) }
            .filterIsInstance<Element>()
            .first { it.tagName == "application" }

        assertEquals(
            "@xml/data_extraction_rules",
            application.getAttribute("android:dataExtractionRules"),
        )
        assertEquals(
            "@xml/full_backup_content",
            application.getAttribute("android:fullBackupContent"),
        )
        // The plan changes only the scope of backups, not whether they exist.
        assertEquals("true", application.getAttribute("android:allowBackup"))
    }
}
