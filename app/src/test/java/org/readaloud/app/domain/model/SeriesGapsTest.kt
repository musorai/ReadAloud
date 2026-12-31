// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class SeriesGapsTest {

    @Test
    fun wholeNumberGapIsReported() {
        assertEquals(listOf(2), SeriesGaps.missingVolumes(listOf("1", "3")))
        assertEquals(listOf(3, 5), SeriesGaps.missingVolumes(listOf("1", "2", "4", "6")))
    }

    @Test
    fun contiguousSeriesHasNoGaps() {
        assertEquals(emptyList<Int>(), SeriesGaps.missingVolumes(listOf("1", "2", "3")))
    }

    @Test
    fun fractionalAndUnknownLabelsNeverInventGaps() {
        assertEquals(emptyList<Int>(), SeriesGaps.missingVolumes(listOf("1.5", null)))
        assertEquals(emptyList<Int>(), SeriesGaps.missingVolumes(listOf("1", "1.5", "2")))
    }

    @Test
    fun aSingleKnownLabelHasNoGaps() {
        assertEquals(emptyList<Int>(), SeriesGaps.missingVolumes(listOf("3")))
        assertEquals(emptyList<Int>(), SeriesGaps.missingVolumes(listOf(null, null)))
    }

    @Test
    fun missingFirstOrLastInstalmentIsUnknownNotReported() {
        // Only gaps strictly between known integers are evidenced.
        assertEquals(emptyList<Int>(), SeriesGaps.missingVolumes(listOf("2", "3")))
        assertEquals(emptyList<Int>(), SeriesGaps.missingVolumes(listOf("1", "2")))
    }

    @Test
    fun whitespaceAndDuplicatesAreTolerated() {
        assertEquals(listOf(2), SeriesGaps.missingVolumes(listOf(" 1 ", "1", "3")))
    }

    /**
     * M47: Knigavuhe labels end with a dot ("1.", "3."). The trailing dot is
     * part of the site's label format, not a fractional marker - it must
     * parse as the whole number, or no gap is ever evidenced there.
     */
    @Test
    fun trailingDotLabelsParseAsWholeNumbers() {
        assertEquals(listOf(2), SeriesGaps.missingVolumes(listOf("1.", "3.")))
        // Mixed formats (raw and dotted) evidence the same gap.
        assertEquals(listOf(2), SeriesGaps.missingVolumes(listOf("1", "3.")))
        // A middle dot stays fractional and invents nothing.
        assertEquals(emptyList<Int>(), SeriesGaps.missingVolumes(listOf("1.", "1.5", "2.")))
    }
}