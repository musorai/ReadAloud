// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.R
import org.readaloud.app.ui.screens.discovery.RecordingOffer

/** Phase 0: connected discovery offers use the shared EN/RU source labels. */
class Phase0SourceLabelsTest {

    @Test
    fun allNineSourcesUseLocalizedLabelResource() {
        val expected = mapOf(
            BookSource.LIBRIVOX to R.string.search_source_librivox,
            BookSource.AKNINGA to R.string.search_source_akniga,
            BookSource.ABS_SERVER to R.string.search_source_abs,
            BookSource.INTERNET_ARCHIVE to R.string.search_source_internet_archive,
            BookSource.KNIGAVUHE to R.string.search_source_knigavuhe,
            BookSource.YANDEX_BOOKS to R.string.search_source_yandex_books,
            BookSource.LIBRO_FM to R.string.search_source_libro_fm,
            BookSource.LITRES to R.string.search_source_litres,
            BookSource.YOUTUBE to R.string.search_source_youtube,
        )
        assertEquals(BookSource.entries.toSet(), expected.keys)
        expected.forEach { (source, labelRes) ->
            val recording = Book(id = "id", source = source, title = "title", author = "author")
            val offer = RecordingOffer(
                recording = recording,
                offer = Offer(
                    provider = source.name,
                    providerId = source.name,
                    external = false,
                    action = OfferAction.PLAY,
                ),
                matchesConstraints = true,
                category = ListeningCategory.FREE,
            )
            assertEquals(source.name, labelRes, offer.providerLabelRes)
        }

        val screen = source("src/main/java/org/readaloud/app/ui/screens/discovery/DiscoveryBookScreen.kt")
        assertFalse("hardcoded discovery sourceLabel when remains", "fun sourceLabel(" in screen)
        assertTrue("stringResource(sourceLabelRes(book.source))" in screen)
        assertTrue("stringResource(option.providerLabelRes)" in screen)
    }

    private fun source(relative: String): String {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val module = if (File(cwd, relative).isFile) cwd else File(cwd, "app")
        return File(module, relative).readText()
    }
}
