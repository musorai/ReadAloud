// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.CatalogGenres
import org.readaloud.app.domain.model.DiscoveryFocus
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.isPrivateSource
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching

/** An inconsistent private scope is closed: empty sources never mean public fan-out. */
internal fun isClosedPrivateQuery(state: SearchUiState, query: DiscoveryQuery): Boolean =
    state.privateOrigin && query.sources.isEmpty()

/**
 * The search session (unified catalogue design 7): builds the federated
 * [DiscoveryQuery] from the on-screen state, executes one page against the
 * discovery repository and collects the browse genre vocabulary. Pure with
 * respect to UI state - the owning ViewModel applies the outcomes.
 */
internal class SearchSession(
    private val discoveryRepository: DiscoveryRepository,
    private val entitySearchRepository: EntitySearchRepository,
    private val settingsRepository: SettingsRepository,
) {
    /**
     * Executes one federated page (unified catalogue design 7): one query
     * composes the enabled sources; the merge, outcomes and coverage notes
     * come back as one DiscoveryResults. A failed fetch is a failed Result,
     * never a crash; cancellation propagates ([catching]). The query carries
     * the caller's per-source cursors (F7.2) - the repository keeps no
     * session state, the caller owns the cursors.
     */
    suspend fun execute(query: DiscoveryQuery, page: Int): Result<DiscoveryResults> =
        catching { discoveryRepository.search(query.copy(page = page)) }

    /**
     * B3: streams per-source snapshots for the search screen. The query
     * carries the caller's per-source cursors (F7.2) - the repository keeps
     * no session state.
     */
    fun searchStream(query: DiscoveryQuery): Flow<DiscoveryResults> =
        discoveryRepository.searchStream(query)

    /** Builds the common query intent from the current session state. */
    suspend fun baseQuery(
        state: SearchUiState,
        text: String = "",
        genres: List<String> = emptyList(),
        canonicalGenreIds: List<String> = emptyList(),
    ): DiscoveryQuery {
        val settings = settingsRepository.settings.first()
        val languages = when (state.languageMode) {
            LanguageFacetMode.PREFERRED -> settings.preferredLanguages
            LanguageFacetMode.ALL -> emptyList()
            LanguageFacetMode.SELECTED -> state.languageSelected
        }
        return DiscoveryQuery(
            text = text,
            focus = if (text.isBlank() && genres.isEmpty() && canonicalGenreIds.isEmpty()) {
                DiscoveryFocus.ALL
            } else {
                state.focus
            },
            sources = if (state.privateOrigin) {
                state.sourceScope.filter(BookSource::isPrivateSource)
            } else {
                state.sourceScope
            },
            languages = languages,
            languagesAll = state.languageMode == LanguageFacetMode.ALL,
            genres = genres,
            canonicalGenreIds = canonicalGenreIds,
            narration = state.narrationFacet,
            duration = state.durationFacet,
            listening = state.listeningFacet,
            sort = state.sortFacet,
            pageSize = SearchUiState.PAGE_SIZE,
            iaAudioType = state.iaAudioType,
            useCatalogueIndex = !state.privateOrigin,
        )
    }

    /**
     * Browse vocabulary union across the enabled sources (genre chips): each
     * chip is a real filter for at least one source, so nothing is offered
     * that no catalogue can honour (design 5.1).
     */
    suspend fun genreOptions(sources: List<BookSource>): List<Pair<String, String>> {
        val options = mutableListOf<Pair<String, String>>()
        if (BookSource.LIBRIVOX in sources) {
            options += CatalogGenres.LIBRIVOX_VERIFIED
                .map { it to it }
        }
        if (BookSource.AKNINGA in sources) {
            options += CatalogGenres.AKNINGA_SECTIONS
        }
        if (BookSource.KNIGAVUHE in sources) {
            // Static vocabulary (finding 13): slug tokens, site labels.
            options += CatalogGenres.KNIGAVUHE_GENRES
        }
        if (BookSource.ABS_SERVER in sources) {
            options += catching {
                entitySearchRepository.genreSuggestions(BookSource.ABS_SERVER)
            }.getOrDefault(emptyList()).map { it to it }
        }
        return options.distinctBy { pair -> pair.first.lowercase() }
    }
}
