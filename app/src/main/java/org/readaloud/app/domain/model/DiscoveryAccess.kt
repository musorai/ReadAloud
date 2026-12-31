// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * The card access classifier (discovery design section 1). Card access is
 * DERIVED from current evidence on every load — account entitlements are
 * checked on the existing detail/action paths and are never persisted into a
 * browse guarantee.
 *
 * Rules honoured here:
 * - A complete usable local copy qualifies (existing playback contract).
 * - A reachable configured Audiobookshelf match from the active library
 *   qualifies for that session.
 * - A registered provider with a structural anonymous guarantee qualifies
 *   (LibriVox / Internet Archive public domain audio; akniga / Knigavuhe
 *   free full recordings — per the eligibility manifest and P0 matrix).
 * - Yandex free windows are Preview (generous but partial).
 * - DRM-blocked audio is Unavailable.
 * - Anonymous Libro.fm/Litres listings without a verified full-access hint
 *   are Unknown — never playable-only eligible, never labelled playable.
 * - An expired entitlement cannot re-qualify a cached title: the caller
 *   passes current evidence only, and nothing is cached as entitled.
 */
object DiscoveryAccess {

    /** Providers with structural anonymous full access (P0 capability matrix). */
    val STRUCTURAL_FULL: Set<BookSource> = setOf(
        BookSource.LIBRIVOX,
        BookSource.INTERNET_ARCHIVE,
        BookSource.AKNINGA,
        BookSource.KNIGAVUHE,
    )

    /** Inputs gathered from EXISTING paths; the classifier computes nothing about entitlements. */
    data class Inputs(
        /** A complete local download exists for this recording (download completeness path). */
        val completeLocalDownload: Boolean = false,
        /** The recording matched the ACTIVE configured Audiobookshelf library this session. */
        val reachableServerLibrary: Boolean = false,
        /** Provider-verified full-access hint for THIS item (e.g. Litres free-collection lane). */
        val itemFullAccessHint: Boolean = false,
        /** Current action-time entitlement for the signed-in provider (never persisted). */
        val currentlyEntitledFull: Boolean = false,
    )

    fun classify(book: Book, inputs: Inputs): AccessEvidence = when {
        inputs.completeLocalDownload -> AccessEvidence(AccessKind.FULL, "complete local copy")
        book.offlineMetadata -> AccessEvidence(AccessKind.UNKNOWN, "saved catalogue metadata")
        inputs.reachableServerLibrary -> AccessEvidence(AccessKind.FULL, "server library")
        inputs.currentlyEntitledFull -> AccessEvidence(AccessKind.FULL, "your library")
        inputs.itemFullAccessHint -> AccessEvidence(AccessKind.FULL, "free collection")
        book.requiresDrm == true -> AccessEvidence(AccessKind.UNAVAILABLE, "protected audio")
        book.source in STRUCTURAL_FULL -> AccessEvidence(AccessKind.FULL, null)
        book.source == BookSource.YANDEX_BOOKS -> AccessEvidence(AccessKind.PREVIEW, "free window")
        book.source == BookSource.LITRES -> AccessEvidence(AccessKind.UNKNOWN, "store listing")
        book.source == BookSource.LIBRO_FM -> AccessEvidence(AccessKind.UNKNOWN, "store listing")
        else -> AccessEvidence(AccessKind.UNKNOWN, null)
    }

    /** The playable-only shelf includes Full access only (design section 1). */
    fun isPlayable(evidence: AccessEvidence): Boolean = evidence.kind == AccessKind.FULL

    /** Mixed mode additionally includes Preview and Unknown (labelled, never playable). */
    fun isMixedEligible(evidence: AccessEvidence): Boolean =
        evidence.kind == AccessKind.FULL ||
            evidence.kind == AccessKind.PREVIEW ||
            evidence.kind == AccessKind.UNKNOWN
}
