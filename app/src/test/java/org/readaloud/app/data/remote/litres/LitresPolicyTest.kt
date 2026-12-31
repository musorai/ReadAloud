// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.BookSource

/**
 * The Litres policy units (LITRES_PROVIDER_DESIGN 3/6, plan LI1.5): the
 * playability predicate is the SINGLE gate for every audio affordance and
 * must be transition-safe (persisted rows outlive entitlement changes;
 * durable offline playback is decision 2.5), and the anonymous-determinable
 * tier rules hold (the DRM boundary, the trial, the buy row, free books).
 */
class LitresPolicyTest {

    private fun chapter(
        localPath: String? = null,
    ) = Chapter(
        id = "litres-54990486-f1",
        bookId = "54990486",
        bookSource = BookSource.LITRES,
        position = 1,
        title = "01.mp3",
        audioUrl = "https://www.litres.ru/download_book_subscr/54990486/1/01.mp3",
        localPath = localPath,
    )

    private fun withFile(): String {
        val f = File.createTempFile("litres-chapter", ".mp3")
        f.writeBytes(ByteArray(64))
        f.deleteOnExit()
        return f.absolutePath
    }

    // ---- the predicate (plan LI1.5; design 3) ----

    @Test
    fun localPlaybackNeedsAnExistingNonEmptyFile() {
        assertTrue(LitresPlayback.canPlayLocally(chapter(localPath = withFile())))
        assertFalse("null path is not playable", LitresPlayback.canPlayLocally(chapter(localPath = null)))
        assertFalse("blank path is not playable", LitresPlayback.canPlayLocally(chapter(localPath = "  ")))
        assertFalse("a missing file is not playable", LitresPlayback.canPlayLocally(chapter(localPath = "/nonexistent/x.mp3")))
        val empty = File.createTempFile("litres-empty", ".mp3").also { it.deleteOnExit() }
        assertFalse("an empty file is not playable", LitresPlayback.canPlayLocally(chapter(localPath = empty.absolutePath)))
    }

    @Test
    fun remotePlaybackAndDownloadsRequireTheFreshTier() {
        assertFalse(LitresPlayback.canPlayRemotely(entitledNow = false))
        assertTrue(LitresPlayback.canPlayRemotely(entitledNow = true))
        assertFalse(LitresPlayback.canDownload(entitledNow = false))
        assertTrue(LitresPlayback.canDownload(entitledNow = true))
    }

    // ---- the anonymous-determinable tier rules (plan LI1.5; design 3/6) ----

    @Test
    fun trialPlaysUnlessDrm() {
        assertTrue(LitresEntitlement.allowsTrial(LitresEntitlement.Tier(hasTrial = true)))
        assertFalse("a DRM-flagged book gets NO inline audio at all",
            LitresEntitlement.allowsTrial(LitresEntitlement.Tier(hasTrial = true, isDrm = true)))
        assertFalse("no fragment, no trial row",
            LitresEntitlement.allowsTrial(LitresEntitlement.Tier(hasTrial = false)))
    }

    @Test
    fun fullAudioNeedsEntitlementOrFreeAndNeverDrm() {
        assertTrue("an entitled book streams (the conjunction itself is K0-gated, not the rule)",
            LitresEntitlement.allowsFullAudio(LitresEntitlement.Tier(entitled = true)))
        assertFalse("DRM never qualifies, even entitled",
            LitresEntitlement.allowsFullAudio(LitresEntitlement.Tier(entitled = true, isDrm = true)))
        // Free books are full-audio candidates (design 6) - the anonymous
        // audio delivery itself is K0 (LI0.4), the RULE is already honest.
        assertTrue(LitresEntitlement.allowsFullAudio(LitresEntitlement.Tier(isFree = true)))
        assertFalse(LitresEntitlement.allowsFullAudio(LitresEntitlement.Tier(isFree = true, isDrm = true)))
    }

    @Test
    fun buyRowShowsOnlyForPurchasableNonFreeBooks() {
        assertTrue(LitresEntitlement.showsBuyRow(LitresEntitlement.Tier(forSale = true)))
        assertFalse("a not-for-sale book never renders a purchase CTA (design 6)",
            LitresEntitlement.showsBuyRow(LitresEntitlement.Tier(forSale = false)))
        assertFalse("a free book has nothing to buy",
            LitresEntitlement.showsBuyRow(LitresEntitlement.Tier(forSale = true, isFree = true)))
    }
}
