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
 * Work-level completion state from "mark as read elsewhere" (plan Task 13.3):
 * the listener says they finished the story through another channel. This is
 * never playback progress and never fabricates positions; it is reversible.
 */
data class WorkState(
    val workKey: String,
    val readElsewhere: Boolean,
    val updatedAt: Long,
)