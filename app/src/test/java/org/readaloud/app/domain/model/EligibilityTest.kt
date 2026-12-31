// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EligibilityTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun parse(text: String) = json.decodeFromString(EligibilityManifest.serializer(), text)

    @Test
    fun approvedCollectionIsPlayable() {
        val manifest = parse(
            """{"collections":[{"id":"librivoxaudio","source":"INTERNET_ARCHIVE","verifiedAt":"2026-12-06",""" +
                """"actions":{"play":true,"download":true,"copyToServer":true}}]}""",
        )
        assertEquals(listOf("librivoxaudio"), Eligibility.playableCollections(manifest, BookSource.INTERNET_ARCHIVE).map { it.id })
        assertTrue(Eligibility.canPlay(manifest, BookSource.INTERNET_ARCHIVE, "librivoxaudio"))
        assertTrue(Eligibility.canDownload(manifest, BookSource.INTERNET_ARCHIVE, "librivoxaudio"))
        assertTrue(Eligibility.canCopyToServer(manifest, BookSource.INTERNET_ARCHIVE, "librivoxaudio"))
    }

    @Test
    fun unverifiedEntryIsExcluded() {
        val manifest = parse(
            """{"collections":[{"id":"x","source":"INTERNET_ARCHIVE","verifiedAt":"","actions":{"play":true}}]}""",
        )
        assertTrue(Eligibility.playableCollections(manifest, BookSource.INTERNET_ARCHIVE).isEmpty())
        assertFalse(Eligibility.canPlay(manifest, BookSource.INTERNET_ARCHIVE, "x"))
    }

    @Test
    fun playDisabledEntryIsExcludedFromPlaybackButOtherSourcesUntouched() {
        val manifest = parse(
            """{"collections":[{"id":"x","source":"INTERNET_ARCHIVE","verifiedAt":"2026-01-01","actions":{"play":false}}]}""",
        )
        assertTrue(Eligibility.playableCollections(manifest, BookSource.INTERNET_ARCHIVE).isEmpty())
        assertFalse(Eligibility.canPlay(manifest, BookSource.INTERNET_ARCHIVE, "x"))
    }

    @Test
    fun copyToServerIsGatedSeparatelyFromPlay() {
        val manifest = parse(
            """{"collections":[{"id":"x","source":"INTERNET_ARCHIVE","verifiedAt":"2026-01-01","actions":{"play":true,"download":true,"copyToServer":false}}]}""",
        )
        assertTrue(Eligibility.canPlay(manifest, BookSource.INTERNET_ARCHIVE, "x"))
        assertTrue(Eligibility.canDownload(manifest, BookSource.INTERNET_ARCHIVE, "x"))
        assertFalse(Eligibility.canCopyToServer(manifest, BookSource.INTERNET_ARCHIVE, "x"))
    }

    @Test
    fun otherSourceCollectionsAreNotReturned() {
        val manifest = parse(
            """{"collections":[{"id":"x","source":"INTERNET_ARCHIVE","verifiedAt":"2026-01-01","actions":{"play":true}}]}""",
        )
        assertTrue(Eligibility.playableCollections(manifest, BookSource.LIBRIVOX).isEmpty())
        assertNull(Eligibility.find(manifest, BookSource.LIBRIVOX, "x"))
    }

    @Test
    fun shippedManifestIsWellFormed() {
        // The committed asset must parse and approve the LibriVox collection. Unit
        // tests run with the module directory as the working directory.
        val file = java.io.File("src/main/assets/eligibility-manifest.json")
        assertTrue("committed manifest must exist", file.exists())
        val manifest = parse(file.readText())
        assertTrue(Eligibility.canPlay(manifest, BookSource.INTERNET_ARCHIVE, "librivoxaudio"))
        // Owner-approved wildcard (decision 2026-12-06): all collections play.
        assertTrue(Eligibility.canPlay(manifest, BookSource.INTERNET_ARCHIVE, "*"))
        assertTrue(Eligibility.canDownload(manifest, BookSource.INTERNET_ARCHIVE, "*"))
        assertTrue(Eligibility.canCopyToServer(manifest, BookSource.INTERNET_ARCHIVE, "librivoxaudio"))
    }
}