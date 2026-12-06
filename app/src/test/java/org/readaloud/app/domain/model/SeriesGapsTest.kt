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
}