// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The launch genre catalog (discovery design section 1): stable IDs, localized
 * label keys, provider actions that stay inside the fixture-verified
 * vocabularies, and explicit zeros for sources the P0 capability matrix
 * marked genre-unsupported.
 */
class DiscoveryGenresTest {

    @Test
    fun everyGenreHasAStaticLabelResource() {
        // The interests sheet resolves labels through GENRE_LABEL_RES (a
        // static, resource-shrinker-visible map) — every launch genre must
        // have exactly one entry, and no stale extras may linger.
        val ids = DiscoveryGenres.ALL.map { it.id }.toSet()
        assertEquals(ids, org.readaloud.app.ui.components.GENRE_LABEL_RES.keys)
    }

    @Test
    fun idsAreUniqueAndNonBlank() {
        val ids = DiscoveryGenres.ALL.map { it.id }
        assertTrue(ids.all { it.isNotBlank() })
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun everyActionStaysInsideTheVerifiedVocabulary() {
        for (genre in DiscoveryGenres.ALL) {
            for ((source, action) in genre.browseActions) {
                when (source) {
                    BookSource.AKNINGA ->
                        assertTrue(
                            "akniga slug $action not in AKNINGA_SECTIONS",
                            CatalogGenres.AKNINGA_SECTIONS.any { it.first == action },
                        )
                    BookSource.KNIGAVUHE ->
                        assertTrue(
                            "knigavuhe slug $action not in KNIGAVUHE_GENRES",
                            CatalogGenres.KNIGAVUHE_GENRES.any { it.first == action },
                        )
                    BookSource.LIBRIVOX ->
                        assertTrue(
                            "librivox label $action not in LIBRIVOX_VERIFIED",
                            action in CatalogGenres.LIBRIVOX_VERIFIED,
                        )
                    BookSource.ABS_SERVER -> Unit // server-side genre names, checked at runtime
                    else -> throw AssertionError("$source must never carry a genre action (P0 explicit zero)")
                }
            }
        }
    }

    @Test
    fun genreUnsupportedSourcesNeverGetActions() {
        // P0 capability matrix: supportsGenreBrowse = false for these.
        for (source in listOf(
            BookSource.YANDEX_BOOKS,
            BookSource.LITRES,
            BookSource.LIBRO_FM,
            BookSource.INTERNET_ARCHIVE,
        )) {
            for (genre in DiscoveryGenres.ALL) {
                assertNull("${genre.id} leaked an action to $source", DiscoveryGenres.action(genre.id, source))
            }
        }
    }

    @Test
    fun ruGenresCarryRuActionsWhereTheVocabularySupportsThem() {
        // The RU market gate: the RU-capable genres act on BOTH RU sources.
        val ruGenres = listOf(
            "fantasy_scifi", "detective_thriller", "fiction_prose", "horror_mystery",
            "classics", "history", "adventure", "science_nonfiction", "biography",
            "psychology_philosophy", "poetry", "children", "humor", "religion", "business",
        )
        for (id in ruGenres) {
            assertNotNull("$id missing on akniga", DiscoveryGenres.action(id, BookSource.AKNINGA))
            assertNotNull("$id missing on Knigavuhe", DiscoveryGenres.action(id, BookSource.KNIGAVUHE))
        }
        // Romance/Drama exist only in the LibriVox vocabulary: an honest zero
        // on the RU sources, never an unfiltered-feed fallback.
        assertNull(DiscoveryGenres.action("romance", BookSource.AKNINGA))
        assertNull(DiscoveryGenres.action("drama_comedy", BookSource.KNIGAVUHE))
        assertEquals("Romance", DiscoveryGenres.action("romance", BookSource.LIBRIVOX))
        assertEquals("Drama", DiscoveryGenres.action("drama_comedy", BookSource.LIBRIVOX))
    }

    @Test
    fun byIdRoundTripsAndLabelKeyStaysStable() {
        val genre = DiscoveryGenres.byId("fantasy_scifi")!!
        assertEquals("fantasy_scifi", genre.id)
        assertEquals("genre_fantasy_scifi", DiscoveryGenres.labelKey("fantasy_scifi"))
        assertNull(DiscoveryGenres.byId("no_such_genre"))
        assertNull(DiscoveryGenres.action("no_such_genre", BookSource.AKNINGA))
    }
}
