// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Entity-oriented search results (product doc section 4.1): the query fans out
 * to sources that support entity search, each group carrying provider-scoped
 * identities so entity pages and follows never merge same-name entities across
 * providers. [books] stays the flat book list; the entity lists drive the
 * grouped view and the entity pages.
 */
data class EntityRef(
    val kind: EntityPageKind,
    val source: BookSource,
    /** Provider identity: author/series id, or the narrator/genre name. */
    val id: String,
    val name: String,
    /** numBooks / numItems as the provider reports it; 0 when unknown. */
    val count: Int = 0,
)

enum class EntityPageKind {
    AUTHOR,
    SERIES,
    NARRATOR,
    GENRE,
    ;

    companion object {
        fun fromStored(value: String?): EntityPageKind? =
            entries.firstOrNull { it.name == value }
    }
}

/** Where an entity page fetches its books from. */
data class EntityRefTarget(
    val kind: EntityPageKind,
    val source: BookSource,
    val id: String,
    val name: String,
)

/** One source failing during fan-out; other sources' results survive (isolation). */
data class EntitySearchFailure(
    val source: BookSource,
    val message: String,
)

data class EntitySearchResults(
    val authors: List<EntityRef> = emptyList(),
    val series: List<EntityRef> = emptyList(),
    val narrators: List<EntityRef> = emptyList(),
    val genres: List<EntityRef> = emptyList(),
    val failures: List<EntitySearchFailure> = emptyList(),
) {
    val isEmpty: Boolean
        get() = authors.isEmpty() && series.isEmpty() &&
            narrators.isEmpty() && genres.isEmpty()
}

/**
 * One entity page's books with its completeness verdict (review round 3,
 * m3): [incomplete] means candidates were omitted - beyond the validation
 * cap, unvalidated within the budget, or dropped by a protection answer -
 * and the page says so instead of reading as the complete listing.
 */
data class EntityBooksPage(
    val books: List<Book> = emptyList(),
    val incomplete: Boolean = false,
    val nextPage: Int? = null,
)