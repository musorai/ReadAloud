// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Cross-provider series matching (Knigavuhe provider design 4, review
 * finding 3): a purely conservative identity decision. Two provider-scoped
 * series listings merge ONLY when the normalized names match AND the authors
 * corroborate; everything uncertain stays separate. The matcher never merges
 * on the name alone, and an anthology never merges with a single-author cycle
 * unless an author token is shared.
 *
 * Name-order differs across providers (akniga cards split "Фамилия Имя",
 * Knigavuhe cards are "Имя Фамилия"), so author comparison is token-set
 * based: case folded, ё unified to е, split on non-letters, one-character
 * tokens (initials) dropped.
 */
object SeriesCrossMatcher {

    /** One side's listing: the series name and the authors its books carry. */
    data class Listing(
        val name: String,
        val authors: List<String>,
    )

    /**
     * The merge decision (design 4):
     * - normalized names must match (both non-blank);
     * - single-author on both sides: the author token sets must be EQUAL;
     * - otherwise (an anthology on either side): some author pair must share
     *   at least one token;
     * - a side without authors never merges (unverified stays separate).
     */
    fun matches(own: Listing, candidate: Listing): Boolean {
        val ownName = normalizeName(own.name)
        val candName = normalizeName(candidate.name)
        if (ownName.isEmpty() || ownName != candName) return false
        val ownAuthors = own.authors.map { authorTokens(it) }.filter { it.isNotEmpty() }
        val candAuthors = candidate.authors.map { authorTokens(it) }.filter { it.isNotEmpty() }
        if (ownAuthors.isEmpty() || candAuthors.isEmpty()) return false
        if (ownAuthors.size == 1 && candAuthors.size == 1) {
            return ownAuthors[0] == candAuthors[0]
        }
        return ownAuthors.any { ownTokens ->
            candAuthors.any { candTokens -> ownTokens.intersect(candTokens).isNotEmpty() }
        }
    }

    /** Case fold, ё->е, quote/guillemet stripping, whitespace collapse. */
    fun normalizeName(name: String?): String {
        if (name.isNullOrBlank()) return ""
        return name.lowercase()
            .replace('ё', 'е')
            .replace(Regex("[«»\"'“”]"), " ")
            // Hyphen/dash variants of the same name ("Ёжик-Ёж" vs "Ежик Еж").
            .replace(Regex("[-–—]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Author name -> normalized token set. Order-insensitive (the providers
     * disagree on given/family order), initials dropped (a single letter
     * corroborates nothing).
     */
    fun authorTokens(author: String?): Set<String> {
        if (author.isNullOrBlank()) return emptySet()
        return author.lowercase()
            .replace('ё', 'е')
            .split(Regex("[^\\p{L}]+"))
            .filter { it.length > 1 }
            .toSet()
    }

    /**
     * Position label -> sortable number. Labels stay VERBATIM for display
     * ("4.1." displays as "4.1."); this is the ordering value only. Accepts
     * "1.", "4.1", "(1)", "1.5"; null/unparseable -> null (unknown order
     * sorts last within its own section, never invented).
     */
    fun parsePosition(label: String?): Double? {
        if (label.isNullOrBlank()) return null
        val m = POSITION_REGEX.find(label) ?: return null
        return m.groupValues[1].replace(',', '.').toDoubleOrNull()
    }

    private val POSITION_REGEX = Regex("""(\d+(?:[.,]\d+)?)""")
}