// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.serialization.Serializable

/**
 * The result kinds an entity-oriented search can focus on (product doc section
 * 4.1). BOOKS is the existing flat result list; the others group results by an
 * entity and open an entity page where the data exists.
 */
enum class EntityType {
    BOOKS,
    AUTHORS,
    SERIES,
    NARRATORS,
    GENRES,
    ;

    companion object {
        fun fromStored(value: String?): EntityType =
            entries.firstOrNull { it.name == value } ?: BOOKS
    }
}

/**
 * A saved, rerunnable query (product doc section 4.1): the query text, entity
 * type, and filters/sort/source scope, not a frozen result list. Rerunning it
 * re-executes against the current catalogues; an unavailable provider or
 * unsupported filter is reported, never silently broadened.
 *
 * [source] null means "all enabled sources" (unified scope); a set source scopes
 * the search to that provider. Serialised to JSON in the saved_searches table.
 */
@Serializable
data class SavedSearchQuery(
    val text: String = "",
    val entityType: EntityType = EntityType.BOOKS,
    /** null = all enabled sources at run time (design 8); a set source stays scoped. */
    val source: BookSource? = null,
    /** Legacy single language tag; kept for lenient decoding of old saves. */
    val language: String? = null,
    val genres: List<String> = emptyList(),
    val narrationType: NarrationType? = null,
    /** Legacy browse sort; kept for lenient decoding of old saves. */
    val sort: BrowseSort? = null,
    /**
     * Unified-catalogue persistence (design 8): the saved search stores the
     * effective query semantics - discovery mode (legacy saves decode to
     * AVAILABLE), the local facets, the language facet and the sort facet.
     * Defaults keep every pre-existing saved search valid and available-only.
     */
    val discoveryMode: DiscoveryMode = DiscoveryMode.AVAILABLE,
    val durationFacet: DurationFacet = DurationFacet.ANY,
    val listeningFacet: ListeningFacet = ListeningFacet.ANY,
    val languages: List<String> = emptyList(),
    val languagesAll: Boolean = false,
    /** DiscoverySort name; null keeps relevance (the query default). */
    val discoverySort: String? = null,
    /**
     * Result focus stored with the search (F7.7); null keeps ALL. The focus
     * is view-only, so the restore never re-queries - it only picks the
     * groups shown.
     */
    val focus: DiscoveryFocus? = null,
    /** IA audio-type preference stored with the search; null keeps ALL. */
    val iaAudioType: IaAudioType? = null,
    /**
     * Canonical [DiscoveryGenres] IDs for a saved genre-only browse. Defaulted
     * so legacy JSON without this key decodes to empty and [genres] keeps its
     * legacy provider-token meaning verbatim.
     */
    val canonicalGenreIds: List<String> = emptyList(),
)

/**
 * A user-saved search. [pinnedToHome] optionally surfaces it as a Home shelf
 * (it reuses the shared shelf renderer); pinning never implies notifications.
 */
data class SavedSearch(
    val id: String,
    val name: String,
    val query: SavedSearchQuery,
    val pinnedToHome: Boolean = false,
    val createdAt: Long,
)