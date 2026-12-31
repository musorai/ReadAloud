// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Cross-catalogue identity and grouping (discovery design section 4).
 *
 * Three concepts, three evidences:
 * - Work: a stable work identifier (enrichment workKey) VERIFIES a group.
 * - Recording: an audiobook edition stays its own row; translations,
 *   narrations, abridgments and dramatizations are never folded together.
 * - Offer: a provider action on a recording (P5), never merged across
 *   stores.
 *
 * A bare title/author hit is a CANDIDATE: it can suggest candidates but
 * NEVER establishes a cross-catalogue group on its own (design: "Bare
 * normalized title and author can generate candidates. They cannot
 * establish a group on their own."). Unrelated works sharing a name, near-
 * identical series titles, translations and text editions all stay
 * separate under this rule.
 *
 * [MATCHER_VERSION] versions the rule: cached identity outcomes keyed to an
 * older version are invalidated (the observation store prunes them) without
 * resetting user data.
 */
object DiscoveryMatcher {

    /** Bump when the grouping rule changes; caches invalidate per version. */
    const val MATCHER_VERSION = "m1"

    enum class MatchConfidence { VERIFIED, CORROBORATED, CANDIDATE }

    data class MatchEvidence(
        val version: String = MATCHER_VERSION,
        /** Enrichment work key when known (the only launch-scope VERIFIED route). */
        val workId: String? = null,
        val confidence: MatchConfidence,
        /** Independent corroborators behind a CORROBORATED claim. */
        val corroborators: List<String> = emptyList(),
    )

    /** Verified work identity (enrichment workKey). Cross-catalogue grouping allowed. */
    fun verifiedWork(workKey: String): MatchEvidence =
        MatchEvidence(workId = workKey, confidence = MatchConfidence.VERIFIED)

    /** Bare title/author similarity: a suggestion, never a group. */
    fun candidate(): MatchEvidence =
        MatchEvidence(confidence = MatchConfidence.CANDIDATE)

    /**
     * The group key for a recording row, or null when the row must stay
     * separate (ungrouped). Launch scope groups ONLY on a verified work key:
     * everything else is per-recording, so a false merge can never happen.
     */
    fun groupKey(book: Book, evidence: MatchEvidence?): String? {
        if (evidence?.confidence == MatchConfidence.VERIFIED && !evidence.workId.isNullOrBlank()) {
            return "work:${evidence.workId}"
        }
        // Even without evidence, two rows from the SAME source may share the
        // work key the source itself declared (workKey) — same-catalogue
        // grouping is the existing dedupe contract, not a cross-catalogue claim.
        return null
    }

    /**
     * The dedupe key the legacy projection uses: verified work key when the
     * source declared one, else the recording identity. Unchanged behaviour
     * for existing callers.
     */
    fun legacyDedupeKey(book: Book): String =
        book.workKey?.takeIf { it.isNotBlank() } ?: "${book.source.name}:${book.id}"
}
