// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Identity grouping (design section 4) and the access classifier (design
 * section 1): conservative identity, honest access, no persisted entitlements.
 */
class DiscoveryMatchAndAccessTest {

    private fun book(
        id: String,
        source: BookSource,
        workKey: String? = null,
        requiresDrm: Boolean? = null,
    ) = Book(id = id, source = source, title = "T $id", author = "A", workKey = workKey, requiresDrm = requiresDrm)

    // --- Identity grouping ---

    @Test
    fun verifiedWorkKeyGroupsAcrossCatalogues() {
        val evidence = DiscoveryMatcher.verifiedWork("OL123W")
        assertEquals(
            "work:OL123W",
            DiscoveryMatcher.groupKey(book("lv", BookSource.LIBRIVOX, workKey = "OL123W"), evidence),
        )
        assertEquals(
            "work:OL123W",
            DiscoveryMatcher.groupKey(book("ia", BookSource.INTERNET_ARCHIVE), evidence),
        )
    }

    @Test
    fun bareTitleAuthorSimilarityNeverGroups() {
        // Design: candidates suggest, they never establish a group.
        assertNull(
            DiscoveryMatcher.groupKey(
                book("a", BookSource.LIBRIVOX),
                DiscoveryMatcher.candidate(),
            ),
        )
        assertNull(DiscoveryMatcher.groupKey(book("a", BookSource.LIBRIVOX), null))
    }

    @Test
    fun ungroupedRowsKeepDistinctRecordingIdentities() {
        // Two rows without verified evidence: separate rows, distinct keys —
        // unrelated works with the same name cannot merge.
        assertNull(DiscoveryMatcher.groupKey(book("x", BookSource.LIBRIVOX), null))
        assertNull(DiscoveryMatcher.groupKey(book("y", BookSource.INTERNET_ARCHIVE), null))
        assertEquals("LIBRIVOX:x", DiscoveryMatcher.legacyDedupeKey(book("x", BookSource.LIBRIVOX)))
        assertEquals("OL9W", DiscoveryMatcher.legacyDedupeKey(book("x", BookSource.LIBRIVOX, workKey = "OL9W")))
    }

    @Test
    fun matcherVersionIsCarriedOnEvidence() {
        assertEquals(DiscoveryMatcher.MATCHER_VERSION, DiscoveryMatcher.verifiedWork("w").version)
        assertEquals(DiscoveryMatcher.MATCHER_VERSION, DiscoveryMatcher.candidate().version)
    }

    // --- Access classification ---

    @Test
    fun completeLocalCopyQualifies() {
        val evidence = DiscoveryAccess.classify(
            book("1", BookSource.LITRES, requiresDrm = true),
            DiscoveryAccess.Inputs(completeLocalDownload = true),
        )
        assertEquals(AccessKind.FULL, evidence.kind)
        assertTrue(DiscoveryAccess.isPlayable(evidence))
    }

    @Test
    fun reachableServerLibraryQualifiesForTheSession() {
        val evidence = DiscoveryAccess.classify(
            book("1", BookSource.ABS_SERVER),
            DiscoveryAccess.Inputs(reachableServerLibrary = true),
        )
        assertEquals(AccessKind.FULL, evidence.kind)
    }

    @Test
    fun structuralFullSourcesQualifyAnonymously() {
        for (source in DiscoveryAccess.STRUCTURAL_FULL) {
            val evidence = DiscoveryAccess.classify(book("1", source), DiscoveryAccess.Inputs())
            assertEquals("$source must be structurally full", AccessKind.FULL, evidence.kind)
        }
    }

    @Test
    fun yandexFreeWindowsArePreview() {
        val evidence = DiscoveryAccess.classify(book("1", BookSource.YANDEX_BOOKS), DiscoveryAccess.Inputs())
        assertEquals(AccessKind.PREVIEW, evidence.kind)
        assertFalse(DiscoveryAccess.isPlayable(evidence))
        assertTrue(DiscoveryAccess.isMixedEligible(evidence))
    }

    @Test
    fun anonymousStoreListingsAreUnknownWithoutAHint() {
        for (source in listOf(BookSource.LITRES, BookSource.LIBRO_FM)) {
            val evidence = DiscoveryAccess.classify(book("1", source), DiscoveryAccess.Inputs())
            assertEquals("$source anonymous must be unknown", AccessKind.UNKNOWN, evidence.kind)
            assertFalse(DiscoveryAccess.isPlayable(evidence))
        }
        // The Litres free-collection lane supplies the item-level hint.
        val hinted = DiscoveryAccess.classify(
            book("1", BookSource.LITRES),
            DiscoveryAccess.Inputs(itemFullAccessHint = true),
        )
        assertEquals(AccessKind.FULL, hinted.kind)
    }

    @Test
    fun drmBlockedAudioIsUnavailable() {
        val evidence = DiscoveryAccess.classify(
            book("1", BookSource.INTERNET_ARCHIVE, requiresDrm = true),
            DiscoveryAccess.Inputs(),
        )
        assertEquals(AccessKind.UNAVAILABLE, evidence.kind)
        assertFalse(DiscoveryAccess.isPlayable(evidence))
    }

    @Test
    fun entitlementsNeverPersistIntoABrowseGuarantee() {
        // The classifier only sees CURRENT evidence; the entitled flag arrives
        // per load and nothing here reads or writes a store.
        val entitledNow = DiscoveryAccess.classify(
            book("1", BookSource.LITRES),
            DiscoveryAccess.Inputs(currentlyEntitledFull = true),
        )
        assertEquals(AccessKind.FULL, entitledNow.kind)
        // The same book with the entitlement gone (anonymous load): the same
        // classify call without the flag degrades honestly.
        val anonymousAgain = DiscoveryAccess.classify(
            book("1", BookSource.LITRES),
            DiscoveryAccess.Inputs(),
        )
        assertEquals(AccessKind.UNKNOWN, anonymousAgain.kind)
    }
}
