// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * A tracked series (product doc section 4.2). Identity is provider-scoped
 * (source + externalId) with a deterministic local id, mirroring follows;
 * the same-name series on another source is a different row. [name] is the
 * provider's label, preserved verbatim.
 */
data class TrackedSeries(
    val id: String,
    val source: BookSource,
    val externalId: String,
    val name: String,
    val updatedAt: Long,
) {
    companion object {
        /** Deterministic identity id, same shape as follows. */
        fun idFor(source: BookSource, externalId: String): String =
            "${source.name}:$externalId"
    }
}

/**
 * One membership of a book in a series. [position] is the provider's own
 * sequence label: fractional ("1.5") and unknown (null) are both valid and
 * are never coerced to integers or invented (plan Task 13.1). [orderIndex]
 * preserves the provider's own ordering for the list it delivered.
 */
data class SeriesBookEntry(
    val seriesId: String,
    val bookId: String,
    val bookSource: BookSource,
    val position: String?,
    val orderIndex: Int,
)

/**
 * A listener's explicit work-level reading status. A false value overrides an
 * imported completion. Neither value changes the playback history.
 */
data class WorkState(
    val workKey: String,
    val readElsewhere: Boolean,
    val updatedAt: Long,
)