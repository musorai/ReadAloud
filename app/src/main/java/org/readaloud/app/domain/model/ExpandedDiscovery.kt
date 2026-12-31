// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * Availability of a metadata-only work against the listener's enabled
 * sources (unified catalogue design 5.4). The three states are deliberately
 * distinct: never a global "does not exist" claim, and a timeout is not
 * unavailability.
 */
enum class MetadataAvailability {
    /** A recording was found among the searched results. */
    FOUND_IN_SOURCES,

    /** Every searched source answered and none carries the work. */
    NONE_IN_SOURCES,

    /** At least one searched source failed or timed out: the check is incomplete. */
    UNKNOWN,
    ;

    companion object {
        fun fromStored(value: String?): MetadataAvailability =
            entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

/**
 * A bibliographic work with no known available recording, from a public
 * metadata service (Open Library). Metadata-only means NO play, resume,
 * download, copy, narrator, duration or progress affordances: those require a
 * real recording (design 5.4).
 */
data class MetadataWork(
    /** Provider work identity, e.g. the Open Library "/works/OLxxxW" key. */
    val workKey: String,
    val title: String,
    val author: String? = null,
    val firstPublishYear: Int? = null,
    /** Provenance shown on the work page ("Open Library"). */
    val provider: String,
    val availability: MetadataAvailability = MetadataAvailability.UNKNOWN,
) {
    companion object {
        const val PROVIDER_OPEN_LIBRARY = "openlibrary"
    }
}

/**
 * The outcome of one expanded discovery query (design 5.4): metadata-only
 * works for the explicitly expanded query. [scopeBlocked] means the query was
 * personal-only or provider-restricted and was NOT sent externally without an
 * explicit scope expansion; [failed] means the external service was
 * unavailable and the successful recording results are retained.
 */
data class ExpandedDiscoveryResults(
    val works: List<MetadataWork> = emptyList(),
    val failed: Boolean = false,
    val scopeBlocked: Boolean = false,
)