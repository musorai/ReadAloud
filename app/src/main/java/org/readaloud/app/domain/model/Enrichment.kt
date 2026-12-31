// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * How confident an enrichment match is (plan Task 16.1/16.2). An ambiguous
 * match stays UNLINKED: the record exists (with provenance) but carries no
 * work identity, and nothing merges on a guess. NONE records a lookup that
 * found nothing usable - it is cached (M51) so the same book does not re-query
 * the provider until the record expires, but the UI treats it as no record.
 */
enum class EnrichmentConfidence {
    EXACT,
    AMBIGUOUS,
    NONE,
    ;

    companion object {
        fun fromStored(value: String?): EnrichmentConfidence? =
            entries.firstOrNull { it.name == value }
    }
}

/**
 * A cached enrichment result with its provenance (source, confidence,
 * verifiedAt). Enrichment never overwrites reliable original metadata or
 * stable ids; it only adds work/edition identity when a match is exact.
 */
data class EnrichmentRecord(
    /** "SOURCE:bookId" the record belongs to. */
    val bookKey: String,
    /** Open Library work id ("OL40762735W"); null when unlinked. */
    val workKey: String?,
    val title: String?,
    val firstPublishYear: Int?,
    /** The provider the match came from, e.g. "openlibrary". */
    val source: String,
    val confidence: EnrichmentConfidence,
    val verifiedAt: Long,
)