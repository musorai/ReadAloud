// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRef
import org.readaloud.app.domain.model.EntitySearchResults

/**
 * Maps the entity-grouped search envelope onto [EntitySearchResults]. Pure and
 * provider-scoped: every ref carries ABS_SERVER as its source, so same-name
 * entities from other providers never merge. Hits with a blank provider id
 * are skipped (an entity page cannot address them).
 */
object AbsEntityMapper {

    fun searchResults(response: AbsSearchResponse): EntitySearchResults = EntitySearchResults(
        authors = response.authors.mapNotNull { hit ->
            if (hit.id.isBlank() || hit.name.isBlank()) null
            else EntityRef(EntityPageKind.AUTHOR, BookSource.ABS_SERVER, hit.id, hit.name, hit.numBooks)
        },
        series = response.series.mapNotNull { hit ->
            if (hit.series.id.isBlank() || hit.series.name.isBlank()) null
            else EntityRef(EntityPageKind.SERIES, BookSource.ABS_SERVER, hit.series.id, hit.series.name, hit.books.size)
        },
        narrators = response.narrators.mapNotNull { hit ->
            if (hit.name.isBlank()) null
            else EntityRef(EntityPageKind.NARRATOR, BookSource.ABS_SERVER, hit.name, hit.name, hit.numBooks)
        },
        genres = response.genres.mapNotNull { hit ->
            if (hit.name.isBlank()) null
            else EntityRef(EntityPageKind.GENRE, BookSource.ABS_SERVER, hit.name, hit.name, hit.numItems)
        },
    )
}