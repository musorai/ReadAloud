// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Pure language/narration filtering for discovery results (product doc section 4).
 *
 * Language: an empty [preferredLanguages] means all languages (no filtering). When
 * set, books in a preferred language are kept; books whose language is unknown are
 * also kept rather than hidden, because a missing language is not evidence a book
 * is in an unwanted one, and hiding it could drop relevant content. Tags compare
 * by PRIMARY subtag ("en-US" satisfies "en"; review remediation F6.3). Equivalence
 * is never inferred from title.
 *
 * Narration: HUMAN_ONLY hides SYNTHETIC recordings but keeps UNKNOWN (with its
 * label elsewhere); UNKNOWN is never silently treated as human. ANY keeps all.
 */
object DiscoveryFilters {

    fun matchesLanguage(language: String?, preferredLanguages: List<String>): Boolean =
        preferredLanguages.isEmpty() || language.isNullOrBlank() ||
            LanguageTags.primarySubtag(language) in preferredLanguages.mapNotNull(LanguageTags::primarySubtag)

    /**
     * Language matching compares PRIMARY subtags (review remediation F6.3):
     * "en-US" satisfies an "en" preference. An unknown book language is kept -
     * absence of data never filters a recording out. An empty preference keeps
     * everything.
     */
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
            val wanted = preferredLanguages
                .mapNotNull { LanguageTags.primarySubtag(it) }
                .toSet()
            result = result.filter {
                it.language == null || LanguageTags.primarySubtag(it.language) in wanted
            }
        }
        return result
    }
}