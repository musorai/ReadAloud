package org.readaloud.app.domain.model

/**
 * Pure language/narration filtering for discovery results (product doc section 4).
 *
 * Language: an empty [preferredLanguages] means all languages (no filtering). When
 * set, books in a preferred language are kept; books whose language is unknown are
 * also kept rather than hidden, because a missing language is not evidence a book
 * is in an unwanted one, and hiding it could drop relevant content. Equivalence is
 * never inferred from title.
 *
 * Narration: HUMAN_ONLY hides SYNTHETIC recordings but keeps UNKNOWN (with its
 * label elsewhere); UNKNOWN is never silently treated as human. ANY keeps all.
 */
object DiscoveryFilters {

    fun applyBooks(
        books: List<Book>,
        preferredLanguages: List<String>,
        narrationPreference: NarrationPreference,
    ): List<Book> {
        var result = books
        if (narrationPreference == NarrationPreference.HUMAN_ONLY) {
            result = result.filter { it.narrationType != NarrationType.SYNTHETIC }
        }
        if (preferredLanguages.isNotEmpty()) {
            val wanted = preferredLanguages.toSet()
            result = result.filter { it.language == null || it.language in wanted }
        }
        return result
    }
}