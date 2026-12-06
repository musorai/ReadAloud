package org.readaloud.app.domain.model

/**
 * Provider-catalog genre vocabularies (product doc section 4). These are the
 * genres the provider's own browse/search actually filters on; the Explore
 * Genres lane and the search chip bar both read from here, so a chip never
 * offers a filter the source cannot honour.
 */
object CatalogGenres {

    /**
     * LibriVox verified genres (English labels, as the catalogue lists them).
     * Kept in sync with the search chip bar; scraped from the LibriVox
     * catalogue on 2026-12-05.
     */
    val LIBRIVOX_VERIFIED: List<String> = listOf(
        "Drama", "Romance", "Science", "Poetry", "History", "Comedy",
        "Literary Fiction", "Biography", "Science Fiction", "Philosophy",
        "Religion", "Satire",
    )
}
