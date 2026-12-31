// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.download.downloadSourceFromStored
import org.readaloud.app.data.local.prefs.decodeStoredSourceSelection
import org.readaloud.app.service.playbackSourceFromStored
import org.readaloud.app.ui.screens.detail.detailSourceFromStored
import org.readaloud.app.ui.screens.detail.previewMediaIdOrNull
import org.readaloud.app.ui.screens.entity.entitySourceFromStored
import org.readaloud.app.ui.screens.player.playerSourceFromStored
import org.readaloud.app.ui.screens.series.seriesSourceFromStored

class StoredSourceConsumerTest {

    @Test
    fun unknownControllerDownloadAndViewModelSourcesFailClosed() {
        val decoders = listOf<(String?) -> BookSource?>(
            ::playbackSourceFromStored,
            ::downloadSourceFromStored,
            ::playerSourceFromStored,
            ::detailSourceFromStored,
            ::entitySourceFromStored,
            ::seriesSourceFromStored,
        )

        decoders.forEach { decode ->
            assertNull(decode(null))
            assertNull(decode(""))
            assertNull(decode("FUTURE_SOURCE"))
            BookSource.entries.forEach { source ->
                assertEquals(source, decode(source.name))
            }
        }
    }

    @Test
    fun enabledSourcesSkipsUnknownWithoutChangingDefaults() {
        val mixed = decodeStoredSourceSelection(" LIBRIVOX, FUTURE_SOURCE, KNIGAVUHE, ")
        assertEquals(listOf("LIBRIVOX", "KNIGAVUHE"), mixed.sourceNames)
        assertFalse(mixed.unknownOnly)

        val unknown = decodeStoredSourceSelection("FUTURE_SOURCE")
        assertEquals(emptyList<String>(), unknown.sourceNames)
        assertTrue(unknown.unknownOnly)

        listOf(null, "", " , ").forEach { stored ->
            val selection = decodeStoredSourceSelection(stored)
            assertEquals(emptyList<String>(), selection.sourceNames)
            assertFalse(selection.unknownOnly)
        }
        assertEquals(
            BookSource.entries.map { it.name },
            decodeStoredSourceSelection(BookSource.entries.joinToString(",") { it.name }).sourceNames,
        )
    }

    @Test
    fun previewIdsKeepLibroAndLitresPrefixesAndRejectOtherSources() {
        BookSource.entries.forEach { source ->
            val expected = when (source) {
                BookSource.LIBRO_FM -> "librofm-preview-book-42"
                BookSource.LITRES -> "litres-preview-book-42"
                else -> null
            }
            assertEquals(expected, previewMediaIdOrNull(source, "book-42"))
        }
    }
}
