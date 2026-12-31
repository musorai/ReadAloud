// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librofm

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter

/**
 * The playability predicate + the entitlement/DRM gate (LIBROFM provider
 * design 3/6/7; the plan review's P8 fix - the gate covers EVERY audio
 * affordance, not just copy).
 */
class LibroFmPolicyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun chapter(localPath: String?): Chapter = Chapter(
        id = "librofm-9781427201447-t1",
        bookId = "9781427201447",
        bookSource = BookSource.LIBRO_FM,
        position = 1,
        title = "Chapter 1",
        audioUrl = "", // the local-only sentinel (design 6): no remote URL exists
        localPath = localPath,
    )

    // --- predicate ---

    @Test
    fun existingNonEmptyFileIsPlayable() {
        val file = tmp.newFile("librofm-9781427201447-t1.mp3").apply { writeBytes(ByteArray(16)) }
        assertTrue(LibroFmPlayback.isPlayable(chapter(file.absolutePath)))
    }

    @Test
    fun missingFileIsNotPlayable() {
        assertFalse(LibroFmPlayback.isPlayable(chapter(tmp.root.resolve("gone.mp3").absolutePath)))
    }

    @Test
    fun emptyFileIsNotPlayable() {
        val file = tmp.newFile("zero.mp3") // 0 bytes
        assertFalse(LibroFmPlayback.isPlayable(chapter(file.absolutePath)))
    }

    @Test
    fun blankOrNullPathIsNotPlayable() {
        assertFalse(LibroFmPlayback.isPlayable(chapter("")))
        assertFalse(LibroFmPlayback.isPlayable(chapter("   ")))
        assertFalse(LibroFmPlayback.isPlayable(chapter(null)))
    }

    @Test
    fun preDownloadSentinelNeverPasses() {
        // The detail-screen shape before any download: localPath is null and
        // the audioUrl sentinel is empty - the chapter must never reach a queue.
        assertFalse(LibroFmPlayback.isPlayable(chapter(null)))
    }

    // --- entitlement/DRM gate ---

    private fun tier(owned: Boolean, forSale: Boolean = true, drm: Boolean = false) =
        LibroFmEntitlement.Tier(owned = owned, forSale = forSale, requiresDrm = drm)

    @Test
    fun samplePlaysForAnonymousNonDrmTitles() {
        assertTrue(LibroFmEntitlement.allowsSample(tier(owned = false)))
    }

    @Test
    fun drmTitlesGetNoInlineAudioAtAll() {
        // Design 3: card + link-out only - the SAMPLE is inline audio too.
        assertFalse(LibroFmEntitlement.allowsSample(tier(owned = true, drm = true)))
        assertFalse(LibroFmEntitlement.allowsOwnedAudio(tier(owned = true, drm = true)))
    }

    @Test
    fun ownedAudioRequiresOwnershipAndNonDrm() {
        assertTrue(LibroFmEntitlement.allowsOwnedAudio(tier(owned = true)))
        assertFalse(LibroFmEntitlement.allowsOwnedAudio(tier(owned = false)))
    }

    @Test
    fun gateIsTheSingleRefusalShapeForEveryAffordance() {
        // The anonymous tier: sample yes, owned audio no.
        val anon = tier(owned = false)
        assertTrue(LibroFmEntitlement.allowsSample(anon))
        assertFalse(LibroFmEntitlement.allowsOwnedAudio(anon))
        // The signed-out-but-DRM shape: nothing inline.
        val anonDrm = tier(owned = false, drm = true)
        assertFalse(LibroFmEntitlement.allowsSample(anonDrm))
        assertFalse(LibroFmEntitlement.allowsOwnedAudio(anonDrm))
    }
}
