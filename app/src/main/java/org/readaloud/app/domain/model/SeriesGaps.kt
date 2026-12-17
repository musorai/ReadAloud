package org.readaloud.app.domain.model

/**
 * A missing instalment is a whole number between labels from the same
 * catalogue. An absent first or last volume has no such evidence. A large
 * jump may be an edition or numbering-system change, so it is inconclusive.
 */
object SeriesGaps {
    fun wholePosition(position: String?): Int? =
        position?.trim()?.removeSuffix(".")?.toIntOrNull()?.takeIf { it > 0 }

    fun missingVolumes(positions: List<String?>): List<Int> =
        positions.mapNotNull(::wholePosition).distinct().sorted()
            .zipWithNext().flatMap { (before, after) ->
                if (after - before in 2..MAX_KNOWN_INTERVAL) (before + 1 until after).toList() else emptyList()
            }

    internal fun firstGapBefore(known: List<Book>, candidate: Book): Int? {
        val next = wholePosition(candidate.seriesPosition) ?: return null
        return missingVolumes(known.filter { it.source == candidate.source }.map { it.seriesPosition })
            .firstOrNull { it < next }
    }

    private const val MAX_KNOWN_INTERVAL = 100
}
