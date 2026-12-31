// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.DiscoveryFocus
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.EntityType
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.SavedSearchQuery
import org.readaloud.app.domain.model.isPrivateSource

/**
 * The one SavedSearchQuery <-> UI state mapping (design 8, M34/M35): save
 * encodes the effective query semantics; rerun restores them; the Home
 * pinned lanes build their preview query through [toDiscoveryQuery] instead
 * of a hand-built copy. All three directions are pure, so save, rerun and
 * the pinned lane stay consistent.
 */
internal object SavedSearchMapper {
    /**
     * Encode the active query (text or genres, source scope, facets,
     * language, narration, focus, IA audio type and sorts) as a saved search.
     * The saved search stores the query, never a frozen result list. A
     * genre-only search (blank text, non-empty genres) saves too (M35).
     */
    fun toQuery(state: SearchUiState): SavedSearchQuery = SavedSearchQuery(
        text = state.query.trim(),
        entityType = EntityType.BOOKS,
        // A single-source transient scope persists as an explicit scope;
        // "all enabled" persists as null and resolves at run time (design 8).
        source = state.sourceScope.singleOrNull(),
        genres = state.activeGenres.toList(),
        canonicalGenreIds = state.activeCanonicalGenreIds.toList(),
        sort = state.browseSort,
        // The saved search stores the effective query semantics (design 8):
        // mode, facets, narration, focus, IA audio type, language and sorts.
        discoveryMode = state.discoveryMode,
        durationFacet = state.durationFacet,
        listeningFacet = state.listeningFacet,
        narrationType = state.narrationFacet,
        focus = state.focus.takeIf { it != DiscoveryFocus.ALL },
        iaAudioType = state.iaAudioType.takeIf { it != IaAudioType.ALL },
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
     * semantics - text or genres, scope, language, narration, focus, IA audio
     * type, facets and sort facet. The text/genres and the discovery mode
     * land in ONE state update (B10): rerunning an expanded saved search
     * comes back expanded. An explicit saved scope stays scoped; the
     * repository intersects it with enablement and explains a disabled scope
     * instead of broadening.
     */
    fun stateUpdate(query: SavedSearchQuery): (SearchUiState) -> SearchUiState {
        val languages = query.languages.ifEmpty {
            query.language?.let { listOf(it) } ?: emptyList()
        }
        val canonicalIds = query.canonicalGenreIds.toSet()
        val genres = if (canonicalIds.isNotEmpty()) emptySet() else query.genres.toSet()
        return {
            it.copy(
                searchVisible = true,
                query = if (genres.isEmpty() && canonicalIds.isEmpty()) query.text else "",
                activeGenres = genres,
                activeCanonicalGenreIds = canonicalIds,
                // An explicit saved scope stays scoped (design 8).
                sourceScope = listOfNotNull(query.source),
                privateOrigin = query.source?.isPrivateSource() == true,
                // Design 8 + B10: text and mode are restored together.
                discoveryMode = query.discoveryMode,
                expandedWorks = emptyList(),
                expandedFailed = false,
                durationFacet = query.durationFacet,
                listeningFacet = query.listeningFacet,
                narrationFacet = query.narrationType,
                focus = query.focus ?: DiscoveryFocus.ALL,
                iaAudioType = query.iaAudioType ?: IaAudioType.ALL,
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

    /**
     * The Home pinned lane preview (M34): the saved semantics as one
     * federated query. The stored sort facet wins; the legacy browse sort
     * maps as before for old saves. The lane is playable-books only, so the
     * discovery mode is deliberately not carried and the entity fan-out is
     * skipped ([DiscoveryQuery.includeEntities] false - F7.10 review). In
     * PREFERRED language mode the lane applies the listener's stored
     * languages, like search does (F7.10 review): pass them in.
     */
    fun toDiscoveryQuery(
        query: SavedSearchQuery,
        preferredLanguages: List<String> = emptyList(),
        page: Int = 0,
        pageSize: Int,
    ): DiscoveryQuery = DiscoveryQuery(
        text = query.text,
        sources = listOfNotNull(query.source),
        genres = if (query.canonicalGenreIds.isNotEmpty()) emptyList() else query.genres,
        canonicalGenreIds = query.canonicalGenreIds,
        languages = query.languages.ifEmpty {
            query.language?.let { listOf(it) }
                ?: if (query.languagesAll) emptyList() else preferredLanguages
        },
        languagesAll = query.languagesAll,
        narration = query.narrationType,
        duration = query.durationFacet,
        listening = query.listeningFacet,
        sort = query.discoverySort?.let(DiscoverySort::fromStored)
            ?: when (query.sort) {
                BrowseSort.NEWEST -> DiscoverySort.RECENT
                BrowseSort.TITLE -> DiscoverySort.TITLE
                BrowseSort.AUTHOR -> DiscoverySort.AUTHOR
                null -> DiscoverySort.RELEVANCE
            },
        focus = query.focus ?: DiscoveryFocus.ALL,
        iaAudioType = query.iaAudioType ?: IaAudioType.ALL,
        includeEntities = false,
        page = page,
        pageSize = pageSize,
    )
}
