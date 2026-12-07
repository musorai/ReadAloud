package org.readaloud.app.ui.screens.search

import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.EntityType
import org.readaloud.app.domain.model.SavedSearchQuery

/**
 * The one SavedSearchQuery <-> UI state mapping (design 8): save encodes the
 * effective query semantics; rerun restores them. Both directions are pure,
 * so the save, the rerun and the Home pinned lanes stay consistent.
 */
internal object SavedSearchMapper {
    /**
     * Phase 12: encode the active query (text, source, genres, sort) as a
     * saved search. The saved search stores the query, never a frozen result
     * list.
     */
    fun toQuery(state: SearchUiState): SavedSearchQuery = SavedSearchQuery(
        text = state.query.trim(),
        entityType = EntityType.BOOKS,
        // A single-source transient scope persists as an explicit
        // scope; "all enabled" persists as null and resolves at
        // run time (design 8).
        source = state.sourceScope.singleOrNull(),
        genres = state.activeGenres.toList(),
        sort = state.browseSort,
        // The saved search stores the effective query semantics
        // (design 8): mode, facets, language and sort.
        discoveryMode = state.discoveryMode,
        durationFacet = state.durationFacet,
        listeningFacet = state.listeningFacet,
        languages = if (state.languageMode == LanguageFacetMode.SELECTED) {
            state.languageSelected
        } else {
            emptyList()
        },
        languagesAll = state.languageMode == LanguageFacetMode.ALL,
        discoverySort = if (state.sortFacet == DiscoverySort.RELEVANCE) {
            null
        } else {
            state.sortFacet.name
        },
    )

    /**
     * Rerun a saved query (design 8): the saved search restores its effective
     * semantics - text, scope, genres, language, facets and sort. An explicit
     * saved scope stays scoped; the repository intersects it with enablement
     * and explains a disabled scope instead of broadening.
     */
    fun stateUpdate(query: SavedSearchQuery): (SearchUiState) -> SearchUiState {
        val languages = query.languages.ifEmpty {
            query.language?.let { listOf(it) } ?: emptyList()
        }
        return {
            it.copy(
                searchVisible = true,
                sourceScope = query.source?.let { s -> listOf(s) } ?: emptyList(),
                // Design 8: the saved search restores its discovery mode.
                // Legacy saves decode to AVAILABLE; an expanded save reruns
                // expanded (the repository still gates a personal-only scope
                // behind an explicit confirmation).
                discoveryMode = query.discoveryMode,
                expandedWorks = emptyList(),
                expandedFailed = false,
                durationFacet = query.durationFacet,
                listeningFacet = query.listeningFacet,
                narrationFacet = query.narrationType,
                sortFacet = query.discoverySort?.let {
                    DiscoverySort.fromStored(it)
                } ?: DiscoverySort.RELEVANCE,
                languageMode = when {
                    query.languagesAll -> LanguageFacetMode.ALL
                    languages.isNotEmpty() -> LanguageFacetMode.SELECTED
                    else -> LanguageFacetMode.PREFERRED
                },
                languageSelected = languages,
            )
        }
    }
}
