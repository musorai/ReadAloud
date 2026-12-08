package org.readaloud.app.domain.model

/**
 * Derives missing instalments of a series from the membership's own sequence
 * labels (plan Task 13.3). Only whole-number labels can evidence a gap:
 * fractional ("1.5") and unknown (null) labels never produce one, and a gap
 * is reported strictly between the lowest and highest known integers - an
 * absent first/last instalment is unknown, never invented.
 */
object SeriesGaps {

    fun missingVolumes(positions: List<String?>): List<Int> {
        // Knigavuhe labels end with a dot ("1.", M47); trim it before the
        // integer parse. "1.5" keeps its dot in the middle and stays unknown.
        val known = positions.mapNotNull { it?.trim()?.removeSuffix(".")?.toIntOrNull() }.toSortedSet()
        if (known.size < 2) return emptyList()
        val gaps = mutableListOf<Int>()
        var previous = known.first()
        for (value in known) {
            while (previous < value - 1) {
                gaps.add(previous + 1)
                previous++
            }
            previous = value
        }
        return gaps
    }
}