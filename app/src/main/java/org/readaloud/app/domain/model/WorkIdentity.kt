// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * The shared title+author matcher for tracked-work availability (review
 * remediation F8.7, finding M44; review round: same normalization as the
 * cross-provider series matcher). One implementation serves both consumers:
 * the bounded scanner recheck, which decides whether a discovery hit is a
 * recording of the tracked work, and `WorkViewModel`, which grounds the
 * availability verdict in the same identity rule.
 *
 * Matching is deliberately conservative - a false "found" claim sends the
 * listener to a wrong recording, a missed one only delays the update:
 *
 * - Titles must match after the [SeriesCrossMatcher] normalization (case
 *   fold, ё->е, dash/quote variants, whitespace collapse) with punctuation
 *   stripped; a blank title never matches.
 * - Authors compare as ORDER-INSENSITIVE token sets ("Herbert, Frank" equals
 *   "Frank Herbert", "Толстой Лев" equals "Лев Толстой"), ё->е folded
 *   ("Алёша" equals "Алеша").
 * - When BOTH authors are known, their token sets must be equal: "Dune" by
 *   Herbert and a homonymous title by another author are different works
 *   (M44's false merge).
 * - When either author is unknown (a tracked work can be tracked without an
 *   author; some catalogue cards omit it), the title match stands: an absent
 *   author cannot disprove the identity.
 */
object WorkIdentity {

    fun matches(
        workTitle: String,
        workAuthor: String?,
        candidateTitle: String,
        candidateAuthor: String?,
    ): Boolean {
        val workTitleKey = normalizeTitle(workTitle)
        if (workTitleKey.isEmpty()) return false
        if (workTitleKey != normalizeTitle(candidateTitle)) return false
        val workTokens = SeriesCrossMatcher.authorTokens(workAuthor)
        val candidateTokens = SeriesCrossMatcher.authorTokens(candidateAuthor)
        if (workTokens.isEmpty() || candidateTokens.isEmpty()) return true
        return workTokens == candidateTokens
    }

    /**
     * Titles compare case-, punctuation- and whitespace-insensitively, with
     * ё folded to е: "Мост Троллей!" and "Мост троллей" are the same title.
     * Digits stay - they distinguish real titles ("Work 1" is not "Work 2").
     */
    fun normalizeTitle(title: String): String =
        SeriesCrossMatcher.normalizeName(title)
            .replace(PUNCTUATION, " ")
            .replace(WHITESPACE, " ")
            .trim()

    private val PUNCTUATION = Regex("\\p{P}+")
    private val WHITESPACE = Regex("\\s+")
}
