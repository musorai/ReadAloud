package org.readaloud.app.data.remote.abs

import org.junit.Assert.assertEquals
import org.junit.Test

class AbsProgressMergeTest {

    private fun progress(seconds: Double, finished: Boolean = false) =
        AbsProgress(libraryItemId = "li", currentTime = seconds, isFinished = finished)

    @Test
    fun missingServerKeepsLocal() {
        assertEquals(5000L, mergeStartPosition(5000L, null))
    }

    @Test
    fun serverNewerWins() {
        assertEquals(9000L, mergeStartPosition(5000L, progress(9.0)))
    }

    @Test
    fun localNewerWins() {
        assertEquals(7000L, mergeStartPosition(7000L, progress(3.0)))
    }

    @Test
    fun tiesPreferServer() {
        assertEquals(5000L, mergeStartPosition(5000L, progress(5.0)))
    }

    @Test
    fun finishedServerFallsBackToLocal() {
        assertEquals(1000L, mergeStartPosition(1000L, progress(20.0, finished = true)))
    }

    @Test
    fun zeroServerTimeFallsBackToLocal() {
        assertEquals(1000L, mergeStartPosition(1000L, progress(0.0)))
    }

    @Test
    fun missingLocalUsesServer() {
        assertEquals(4000L, mergeStartPosition(null, progress(4.0)))
    }
}