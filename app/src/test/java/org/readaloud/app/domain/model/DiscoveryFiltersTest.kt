// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class DiscoveryFiltersTest {

    private fun book(id: String, language: String?, narration: NarrationType) =
        Book(id = id, source = BookSource.LIBRIVOX, title = id, author = "A", language = language, narrationType = narration)

    @Test
    fun emptyLanguagesKeepsEverything() {
        val books = listOf(book("1", "de", NarrationType.HUMAN), book("2", null, NarrationType.UNKNOWN))
        val result = DiscoveryFilters.applyBooks(books, emptyList(), NarrationPreference.ANY)
        assertEquals(2, result.size)
    }

    @Test
    fun languageFilterKeepsMatchesAndUnknowns() {
        val books = listOf(
            book("1", "de", NarrationType.HUMAN),
            book("2", "en", NarrationType.HUMAN),
            book("3", null, NarrationType.UNKNOWN), // unknown is kept, not hidden
        )
        val result = DiscoveryFilters.applyBooks(books, listOf("de"), NarrationPreference.ANY)
        assertEquals(listOf("1", "3"), result.map { it.id })
    }

    @Test
    fun multiplePreferredLanguages() {
        val books = listOf(book("1", "de", NarrationType.HUMAN), book("2", "fr", NarrationType.HUMAN), book("3", "ja", NarrationType.HUMAN))
        val result = DiscoveryFilters.applyBooks(books, listOf("de", "fr"), NarrationPreference.ANY)
        assertEquals(listOf("1", "2"), result.map { it.id })
    }

    @Test
    fun humanOnlyHidesSyntheticButKeepsUnknown() {
        val books = listOf(
            book("1", null, NarrationType.HUMAN),
            book("2", null, NarrationType.SYNTHETIC),
            book("3", null, NarrationType.UNKNOWN),
        )
        val result = DiscoveryFilters.applyBooks(books, emptyList(), NarrationPreference.HUMAN_ONLY)
        assertEquals(listOf("1", "3"), result.map { it.id })
    }

    @Test
    fun anyShowsSynthetic() {
        val books = listOf(book("1", null, NarrationType.SYNTHETIC))
        val result = DiscoveryFilters.applyBooks(books, emptyList(), NarrationPreference.ANY)
        assertEquals(1, result.size)
    }

    @Test
    fun combinedLanguageAndNarrationFilters() {
        val books = listOf(
            book("1", "de", NarrationType.HUMAN),
            book("2", "de", NarrationType.SYNTHETIC), // hidden by HUMAN_ONLY
            book("3", "en", NarrationType.HUMAN),     // hidden by language
        )
        val result = DiscoveryFilters.applyBooks(books, listOf("de"), NarrationPreference.HUMAN_ONLY)
        assertEquals(listOf("1"), result.map { it.id })
    }
}