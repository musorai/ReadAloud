// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryQuery

/** Pure genre-token mapping for the offline catalogue index. */
class OfflineCatalogueGenreTokensTest {

    @Test
    fun canonicalFantasyScifiMapsToNormalizedPerSourceTokens() {
        val query = DiscoveryQuery(canonicalGenreIds = listOf("fantasy_scifi"))
        assertEquals(listOf("fantasy", "фантастика фэнтези"), offlineGenreTokens(BookSource.AKNINGA, query))
        assertEquals(listOf("fantastika", "фантастика и фэнтези"), offlineGenreTokens(BookSource.KNIGAVUHE, query))
        assertEquals(listOf("science fiction"), offlineGenreTokens(BookSource.LIBRIVOX, query))
        assertEquals(
            listOf("science fiction fantasy"),
            offlineGenreTokens(BookSource.ABS_SERVER, query),
        )
    }

    @Test
    fun canonicalQueryTakesPrecedenceOverLegacyTokensOfflineJustLikeOnline() {
        val mixed = DiscoveryQuery(
            canonicalGenreIds = listOf("fantasy_scifi"),
            genres = listOf("legacy-slug"),
        )
        assertEquals(listOf("fantasy", "фантастика фэнтези"), offlineGenreTokens(BookSource.AKNINGA, mixed))
        assertTrue(offlineGenreTokens(BookSource.LITRES, DiscoveryQuery(canonicalGenreIds = listOf("romance"), genres = listOf("Romance"))).isEmpty())
    }

    @Test
    fun unsupportedSourceAndUnknownCanonicalIdYieldEmptyMappedTokens() {
        val query = DiscoveryQuery(canonicalGenreIds = listOf("fantasy_scifi"))
        assertTrue(offlineGenreTokens(BookSource.LITRES, query).isEmpty())
        assertTrue(offlineGenreTokens(BookSource.INTERNET_ARCHIVE, query).isEmpty())
        assertTrue(offlineGenreTokens(BookSource.YANDEX_BOOKS, query).isEmpty())

        val unknown = DiscoveryQuery(canonicalGenreIds = listOf("not_a_genre"))
        assertTrue(offlineGenreTokens(BookSource.AKNINGA, unknown).isEmpty())
    }

    @Test
    fun legacyQueryGenresStillMapToNormalizedTokens() {
        val legacy = DiscoveryQuery(genres = listOf("Science Fiction", "Детективы"))
        assertEquals(
            listOf("science fiction", "детективы"),
            offlineGenreTokens(BookSource.LIBRIVOX, legacy),
        )
        // Legacy tokens are not gated by canonical mapping availability.
        assertEquals(
            listOf("science fiction", "детективы"),
            offlineGenreTokens(BookSource.LITRES, legacy),
        )
    }
}
