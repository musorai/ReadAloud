package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.EntitySearchResults

/**
 * Entity search over the sources that support it (product doc section 4.1).
 * A source without entity search is never silently substituted: [supports]
 * gates the fan-out and unsupported requests report, never broaden.
 */
interface EntitySearchRepository {
    fun supports(source: BookSource): Boolean
    suspend fun search(query: String, source: BookSource): EntitySearchResults
    suspend fun booksFor(target: EntityRefTarget): List<Book>
}