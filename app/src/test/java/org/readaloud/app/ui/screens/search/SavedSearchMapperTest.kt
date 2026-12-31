// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.DiscoveryFocus
import org.readaloud.app.domain.model.DiscoveryMode
import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.DurationFacet
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.ListeningFacet
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.SavedSearchQuery

/**
 * The one SavedSearchQuery <-> UI state mapping (F7.7, M34/M35): a save,
 * rerun and Home pinned lane all read the same semantics. Round trip,
 * genre-only saves, B10 (an expanded saved search reruns expanded) and the
 * pinned-lane query mapping.
 */
class SavedSearchMapperTest {

    private fun richState(): SearchUiState = SearchUiState(
        query = "tolkien",
        sourceScope = listOf(BookSource.LIBRIVOX),
        activeGenres = emptySet(),
        discoveryMode = DiscoveryMode.EXPANDED,
        durationFacet = DurationFacet.MEDIUM,
        listeningFacet = ListeningFacet.IN_PROGRESS,
        narrationFacet = NarrationType.HUMAN,
        focus = DiscoveryFocus.BOOKS,
        iaAudioType = IaAudioType.AUDIOBOOKS,
        languageMode = LanguageFacetMode.SELECTED,
        languageSelected = listOf("en", "de"),
        sortFacet = DiscoverySort.TITLE,
    )

    @Test
    fun saveThenRerunRestoresEveryStoredSemantics() {
        val saved = SavedSearchMapper.toQuery(richState())
        assertEquals("tolkien", saved.text)
        assertEquals(BookSource.LIBRIVOX, saved.source)
        assertEquals(DiscoveryMode.EXPANDED, saved.discoveryMode)
        assertEquals(DurationFacet.MEDIUM, saved.durationFacet)
        assertEquals(ListeningFacet.IN_PROGRESS, saved.listeningFacet)
        assertEquals(NarrationType.HUMAN, saved.narrationType)
        assertEquals(DiscoveryFocus.BOOKS, saved.focus)
        assertEquals(IaAudioType.AUDIOBOOKS, saved.iaAudioType)
        assertEquals(listOf("en", "de"), saved.languages)
        assertTrue(saved.languagesAll.not())
        assertEquals("TITLE", saved.discoverySort)

        val restored = SearchUiState().let { SavedSearchMapper.stateUpdate(saved)(it) }
        assertEquals("tolkien", restored.query)
        assertTrue(restored.searchVisible)
        assertEquals(BookSource.LIBRIVOX, restored.sourceScope.single())
        assertEquals(DiscoveryMode.EXPANDED, restored.discoveryMode)
        assertEquals(DurationFacet.MEDIUM, restored.durationFacet)
        assertEquals(ListeningFacet.IN_PROGRESS, restored.listeningFacet)
        assertEquals(NarrationType.HUMAN, restored.narrationFacet)
        assertEquals(DiscoveryFocus.BOOKS, restored.focus)
        assertEquals(IaAudioType.AUDIOBOOKS, restored.iaAudioType)
        assertEquals(LanguageFacetMode.SELECTED, restored.languageMode)
        assertEquals(listOf("en", "de"), restored.languageSelected)
        assertEquals(DiscoverySort.TITLE, restored.sortFacet)
    }

    @Test
    fun genreOnlySearchSavesAndRestoresAsGenreMode() {
        val state = SearchUiState(query = "", activeGenres = setOf("Drama", "Fantasy"))
        val saved = SavedSearchMapper.toQuery(state)
        assertTrue(saved.text.isEmpty())
        assertEquals(setOf("Drama", "Fantasy"), saved.genres.toSet())

        val restored = SavedSearchMapper.stateUpdate(saved)(SearchUiState())
        assertEquals("", restored.query)
        assertEquals(setOf("Drama", "Fantasy"), restored.activeGenres)
    }

    @Test
    fun expandedSavedSearchRerunsExpandedTogetherWithItsText() {
        // B10: text and mode land in one state update - an expanded saved
        // search comes back expanded.
        val saved = SavedSearchQuery(text = "dune", discoveryMode = DiscoveryMode.EXPANDED)
        val restored = SavedSearchMapper.stateUpdate(saved)(SearchUiState())
        assertEquals("dune", restored.query)
        assertEquals(DiscoveryMode.EXPANDED, restored.discoveryMode)
    }

    @Test
    fun legacyLanguageOnlySaveDecodesToSelectedLanguages() {
        val legacy = SavedSearchQuery(text = "old", language = "ru")
        val restored = SavedSearchMapper.stateUpdate(legacy)(SearchUiState())
        assertEquals(LanguageFacetMode.SELECTED, restored.languageMode)
        assertEquals(listOf("ru"), restored.languageSelected)
    }

    @Test
    fun languagesAllDecodesToAllMode() {
        val saved = SavedSearchMapper.toQuery(
            SearchUiState(languageMode = LanguageFacetMode.ALL),
        )
        assertTrue(saved.languages.isEmpty())
        assertTrue(saved.languagesAll)
        val restored = SavedSearchMapper.stateUpdate(saved)(SearchUiState())
        assertEquals(LanguageFacetMode.ALL, restored.languageMode)
    }

    @Test
    fun defaultStateSavesDefaultsAndStaysAvailable() {
        val saved = SavedSearchMapper.toQuery(SearchUiState())
        assertNull(saved.source)
        assertEquals(DiscoveryMode.AVAILABLE, saved.discoveryMode)
        assertNull(saved.narrationType)
        assertNull(saved.focus)
        assertNull(saved.iaAudioType)
        assertNull(saved.discoverySort)
        assertFalse(saved.languagesAll)
    }

    @Test
    fun pinnedLaneQueryCarriesTheStoredSemantics() {
        val saved = SavedSearchQuery(
            text = "german tales",
            source = BookSource.LIBRIVOX,
            genres = listOf("Drama"),
            languages = listOf("de"),
            narrationType = NarrationType.HUMAN,
            durationFacet = DurationFacet.SHORT,
            listeningFacet = ListeningFacet.COMPLETED,
            discoverySort = "TITLE",
            focus = DiscoveryFocus.BOOKS,
            iaAudioType = IaAudioType.AUDIOBOOKS,
        )
        val query = SavedSearchMapper.toDiscoveryQuery(saved, pageSize = 10)
        assertEquals("german tales", query.text)
        assertEquals(listOf(BookSource.LIBRIVOX), query.sources)
        assertEquals(listOf("Drama"), query.genres)
        assertEquals(listOf("de"), query.languages)
        assertEquals(NarrationType.HUMAN, query.narration)
        assertEquals(DurationFacet.SHORT, query.duration)
        assertEquals(ListeningFacet.COMPLETED, query.listening)
        assertEquals(DiscoverySort.TITLE, query.sort)
        assertEquals(DiscoveryFocus.BOOKS, query.focus)
        assertEquals(IaAudioType.AUDIOBOOKS, query.iaAudioType)
        assertEquals(10, query.pageSize)
    }

    @Test
    fun pinnedLaneLegacyBrowseSortMapsForOldSaves() {
        assertEquals(
            DiscoverySort.RECENT,
            SavedSearchMapper.toDiscoveryQuery(
                SavedSearchQuery(sort = BrowseSort.NEWEST),
                pageSize = 10,
            ).sort,
        )
        assertEquals(
            DiscoverySort.AUTHOR,
            SavedSearchMapper.toDiscoveryQuery(
                SavedSearchQuery(sort = BrowseSort.AUTHOR),
                pageSize = 10,
            ).sort,
        )
        // The stored sort facet wins over the legacy browse sort.
        assertEquals(
            DiscoverySort.DURATION,
            SavedSearchMapper.toDiscoveryQuery(
                SavedSearchQuery(sort = BrowseSort.AUTHOR, discoverySort = "DURATION"),
                pageSize = 10,
            ).sort,
        )
    }

    // --- Canonical genre IDs in SavedSearchQuery ---

    private val json = kotlinx.serialization.json.Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    @Test
    fun legacyJsonWithoutCanonicalGenreIdsDecodesToEmptyAndKeepsGenres() {
        val legacyJson = """
            {"text":"old text","entityType":"BOOKS","genres":["Drama","fantasy"],"discoveryMode":"AVAILABLE"}
        """.trimIndent()
        val decoded = json.decodeFromString(SavedSearchQuery.serializer(), legacyJson)
        assertTrue(decoded.canonicalGenreIds.isEmpty())
        assertEquals(listOf("Drama", "fantasy"), decoded.genres)
        assertEquals("old text", decoded.text)
    }

    @Test
    fun canonicalGenreIdsRoundTripJsonAndFlowThroughMapperDirections() {
        val state = SearchUiState(
            query = "",
            activeGenres = emptySet(),
            activeCanonicalGenreIds = setOf("fantasy_scifi", "classics"),
        )
        val saved = SavedSearchMapper.toQuery(state)
        assertEquals(setOf("fantasy_scifi", "classics"), saved.canonicalGenreIds.toSet())
        assertTrue(saved.genres.isEmpty())

        val encoded = json.encodeToString(SavedSearchQuery.serializer(), saved)
        val decoded = json.decodeFromString(SavedSearchQuery.serializer(), encoded)
        assertEquals(saved.canonicalGenreIds.toSet(), decoded.canonicalGenreIds.toSet())

        val restored = SavedSearchMapper.stateUpdate(decoded)(
            SearchUiState(query = "stale text", activeGenres = setOf("Drama")),
        )
        assertEquals(setOf("fantasy_scifi", "classics"), restored.activeCanonicalGenreIds)
        assertTrue(restored.activeGenres.isEmpty())
        assertEquals("", restored.query)

        val discoveryQuery = SavedSearchMapper.toDiscoveryQuery(decoded, pageSize = 20)
        assertEquals(saved.canonicalGenreIds.toSet(), discoveryQuery.canonicalGenreIds.toSet())
        assertTrue(discoveryQuery.genres.isEmpty())
    }

    @Test
    fun conflictingGenreFieldsPreferCanonicalWithoutMixingModes() {
        val both = SavedSearchQuery(genres = listOf("Drama"), canonicalGenreIds = listOf("fantasy_scifi"))
        val restored = SavedSearchMapper.stateUpdate(both)(SearchUiState())
        assertTrue(restored.activeGenres.isEmpty())
        assertEquals(setOf("fantasy_scifi"), restored.activeCanonicalGenreIds)
        val dq = SavedSearchMapper.toDiscoveryQuery(both, pageSize = 20)
        assertTrue(dq.genres.isEmpty())
        assertEquals(listOf("fantasy_scifi"), dq.canonicalGenreIds)
    }

    @Test
    fun legacyStateUpdateKeepsGenresIdentically() {
        val legacy = SavedSearchQuery(text = "ignored when genres set", genres = listOf("Drama", "fantasy"))
        val restored = SavedSearchMapper.stateUpdate(legacy)(SearchUiState())
        assertEquals(setOf("Drama", "fantasy"), restored.activeGenres)
        assertTrue(restored.activeCanonicalGenreIds.isEmpty())
        assertEquals("", restored.query)

        val textOnly = SavedSearchMapper.stateUpdate(SavedSearchQuery(text = "plain"))(SearchUiState())
        assertEquals("plain", textOnly.query)
        assertTrue(textOnly.activeGenres.isEmpty())
        assertTrue(textOnly.activeCanonicalGenreIds.isEmpty())
    }
}
