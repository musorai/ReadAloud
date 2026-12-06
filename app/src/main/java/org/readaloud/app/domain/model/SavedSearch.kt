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
    val source: BookSource? = null,
    val language: String? = null,
    val genres: List<String> = emptyList(),
    val narrationType: NarrationType? = null,
    val sort: BrowseSort? = null,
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