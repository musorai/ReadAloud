// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceCapabilityRegistryTest {

    @Test
    fun publicSourcesOfferCopyToServerAndDownload() {
        for (source in listOf(BookSource.LIBRIVOX, BookSource.AKNINGA)) {
            val caps = SourceCapabilityRegistry.of(source)
            assertTrue("$source must support download", caps.supportsDownload)
            assertTrue("$source must support copy to server", caps.supportsCopyToServer)
            assertNotNull("$source must carry a licence note", caps.licenseNote)
        }
    }

    @Test
    fun serverSourceDoesNotOfferCopyToServer() {
        // A server book already lives on the server; copying it there is meaningless.
        val caps = SourceCapabilityRegistry.of(BookSource.ABS_SERVER)
        assertFalse(caps.supportsCopyToServer)
        assertTrue(caps.supportsDownload)
        assertTrue(caps.supportsSeries)
        assertTrue(caps.supportsEntitySearch)
    }

    @Test
    fun libriVoxHasNoServerSideSeriesOrEntitySearch() {
        val caps = SourceCapabilityRegistry.of(BookSource.LIBRIVOX)
        assertFalse(caps.supportsSeries)
        assertFalse(caps.supportsEntitySearch)
        assertTrue(caps.supportsLanguageFilter) // client-side
        assertTrue(caps.supportsAuthorBrowse)
        assertTrue(caps.supportsNarratorBrowse)
    }

    @Test
    fun aknigaIsRussianOnly() {
        val caps = SourceCapabilityRegistry.of(BookSource.AKNINGA)
        assertFalse(caps.supportsLanguageFilter)
        assertFalse(caps.supportsAuthorBrowse)
        assertFalse(caps.supportsNarratorBrowse)
        assertTrue(caps.supportsGenreBrowse) // sections
    }

    @Test
    fun everySourceHasCapabilities() {
        for (source in BookSource.entries) {
            assertNotNull(SourceCapabilityRegistry.of(source))
        }
    }
}