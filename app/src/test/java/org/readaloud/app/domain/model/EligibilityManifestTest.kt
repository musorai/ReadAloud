// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.remote.internetarchive.dto.IAFile
import org.readaloud.app.data.remote.internetarchive.dto.IAMetadata
import org.readaloud.app.data.remote.internetarchive.dto.IAMetadataResponse
import org.readaloud.app.data.remote.internetarchive.toBookDetails

/**
 * The control-matrix rows for the eligibility manifest (docs/e2e-testing.md
 * Phase 14), against the SHIPPED asset (app/src/main/assets/
 * eligibility-manifest.json) plus synthesized entries:
 * - valid entries load, unverified entries are excluded, and play / download
 *   / copy-to-server are gated per action;
 * - the manifest identifies the LibriVox mirror collection on the Internet
 *   Archive as its own verified entry (the documented public-domain subset
 *   beside the owner-approved wildcard), and IA's derivative files never
 *   become chapters.
 *
 * ("LibriVox mirror detection" in the register predates the current design:
 * the code has no LibriVox-specific mirror matcher - IA/LibriVox mirroring
 * is expressed as the manifest's `librivoxaudio` collection entry, and
 * cross-provider mirroring runs through enrichment workKeys. This class
 * tests what the manifest actually carries.)
 */
class EligibilityManifestTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /** The committed asset, parsed the way the IA repository parses it. */
    private fun shippedManifest(): EligibilityManifest =
        json.decodeFromString(
            EligibilityManifest.serializer(),
            java.io.File("src/main/assets/eligibility-manifest.json").readText(),
        )

    @Test
    fun validEntriesLoadUnverifiedExcludedPerActionEligibility() {
        val manifest = shippedManifest()

        // Valid entries load with their evidence, version and actions intact
        // (INTERNET_ARCHIVE + LIBRO_FM - the L0.4/L3.6 owner decisions).
        assertEquals(4, manifest.collections.size)
        manifest.collections.forEach { entry ->
            assertTrue("entry ${entry.id} ships unverified", entry.isVerified)
            assertNotNull("entry ${entry.id} must carry evidence", entry.evidenceUrl)
            assertNotNull("entry ${entry.id} must carry an evidence quote", entry.evidenceQuote)
        }

        // Unverified entries are excluded: unknown rights never imply
        // permission, so a missing verifiedAt drops the entry everywhere.
        val unverified = ApprovedCollection(
            id = "audio_music",
            source = "INTERNET_ARCHIVE",
            actions = EligibilityActions(play = true, download = true, copyToServer = true),
            verifiedAt = null,
        )
        val withUnverified = manifest.copy(collections = manifest.collections + unverified)
        assertTrue(Eligibility.playableCollections(withUnverified, BookSource.INTERNET_ARCHIVE)
            .none { it.id == "audio_music" })
        assertFalse(Eligibility.canPlay(withUnverified, BookSource.INTERNET_ARCHIVE, "audio_music"))
        assertFalse(Eligibility.canDownload(withUnverified, BookSource.INTERNET_ARCHIVE, "audio_music"))
        assertFalse(Eligibility.canCopyToServer(withUnverified, BookSource.INTERNET_ARCHIVE, "audio_music"))
        assertNull(Eligibility.find(withUnverified, BookSource.INTERNET_ARCHIVE, "audio_music"))

        // Per-action eligibility: every action is recorded and gated
        // separately; a partial grant never implies the others.
        val partial = ApprovedCollection(
            id = "partial",
            source = "INTERNET_ARCHIVE",
            actions = EligibilityActions(play = true, download = false, copyToServer = false),
            verifiedAt = "2026-12-06",
        )
        val withPartial = manifest.copy(collections = manifest.collections + partial)
        assertTrue(Eligibility.canPlay(withPartial, BookSource.INTERNET_ARCHIVE, "partial"))
        assertFalse(Eligibility.canDownload(withPartial, BookSource.INTERNET_ARCHIVE, "partial"))
        assertFalse(Eligibility.canCopyToServer(withPartial, BookSource.INTERNET_ARCHIVE, "partial"))
        // Playback-restricted discovery sees the entry, downloads do not pass.
        assertTrue(
            Eligibility.playableCollections(withPartial, BookSource.INTERNET_ARCHIVE)
                .any { it.id == "partial" },
        )
    }

    @Test
    fun librivoxMirrorCollectionDetectedAndDerivativeFilesExcluded() {
        val manifest = shippedManifest()

        // The LibriVox mirror on the Internet Archive is its own verified,
        // fully-approved entry - findable by id, beside the owner-approved
        // wildcard that approves ALL IA collections.
        val librivoxMirror = Eligibility.find(manifest, BookSource.INTERNET_ARCHIVE, "librivoxaudio")
        assertNotNull(librivoxMirror)
        assertTrue(librivoxMirror!!.isVerified)
        assertTrue(Eligibility.canPlay(manifest, BookSource.INTERNET_ARCHIVE, "librivoxaudio"))
        assertTrue(Eligibility.canDownload(manifest, BookSource.INTERNET_ARCHIVE, "librivoxaudio"))
        assertTrue(Eligibility.canCopyToServer(manifest, BookSource.INTERNET_ARCHIVE, "librivoxaudio"))
        assertTrue(
            "the wildcard approves IA collections",
            Eligibility.canPlay(manifest, BookSource.INTERNET_ARCHIVE, "*"),
        )
        // The approved IA catalogue is exactly these two entries; other
        // sources are untouched.
        assertEquals(
            listOf("librivoxaudio"),
            Eligibility.playableCollections(manifest, BookSource.INTERNET_ARCHIVE).map { it.id }
                .filterNot { it == "*" },
        )
        assertTrue(Eligibility.playableCollections(manifest, BookSource.LIBRIVOX).isEmpty())

        // Derivative files never become chapters: only real audio passes the
        // mapper's allowlist/extension gate; covers, archives, playlists,
        // OCR, metadata, torrents and spectrograms are all excluded.
        val details = IAMetadataResponse(
            metadata = IAMetadata(
                identifier = "mirror_item",
                title = kotlinx.serialization.json.JsonPrimitive("Mirrored Recording"),
                language = kotlinx.serialization.json.JsonPrimitive("eng"),
            ),
            files = listOf(
                IAFile(name = "mirror_item_64kb.mp3", format = "64Kbps MP3", length = "100.0"),
                IAFile(name = "mirror_item_64kb_2.mp3", format = "64Kbps MP3", length = "150.0"),
                IAFile(name = "mirror_item_vbr.mp3", format = "VBR MP3", length = "100.0"),
                // Derivatives and metadata, in IA's own naming:
                IAFile(name = "__ia_thumb.jpg", format = "JPEG"),
                IAFile(name = "mirror_item.zip", format = "ZIP"),
                IAFile(name = "mirror_item_files.xml", format = "Metadata"),
                IAFile(name = "mirror_item_chocr.html.gz", format = "Additional Text OCR"),
                IAFile(name = "mirror_item_djvu.txt", format = "DjVu"),
                IAFile(name = "mirror_item.playlist.m3u", format = "Playlist"),
                IAFile(name = "mirror_item.png", format = "PNG"),
                IAFile(name = "mirror_item_archive.torrent", format = "Metadata"),
                IAFile(name = "mirror_item_spectrogram.png", format = "Spectrogram"),
                IAFile(name = "mirror_item_scandata.xml", format = "Scandata"),
            ),
        ).toBookDetails()

        assertEquals(2, details.chapters.size)
        assertEquals(
            listOf("mirror_item:mirror_item_64kb.mp3", "mirror_item:mirror_item_64kb_2.mp3"),
            details.chapters.map { it.id },
        )
    }
}
