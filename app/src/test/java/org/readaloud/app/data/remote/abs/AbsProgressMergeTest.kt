package org.readaloud.app.data.remote.abs

import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.readaloud.app.di.NetworkModule
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.testing.AbsMockHarness

/**
 * F3.7 (H6/T2): the ABS progress merge and the coordinate mapping.
 *
 * The merge rule is DESIGN.md's: the progress with the NEWER timestamp wins
 * (server `lastUpdate` vs local `updatedAt`; ties and missing timestamps
 * prefer the server); a finished or zero server record never wins. The
 * server's position is BOOK-ABSOLUTE and maps back onto the chapter list —
 * inside track 2 it lands in track 2, a boundary at a track start lands on
 * that track, and with unknown durations the position stays with chapter 0
 * and can never look finished (M16). Test case names say what they assert.
 */
class AbsProgressMergeTest {

    private val json: Json = NetworkModule.provideJson()

    /** Three 8s tracks: offsets 0 / 8000 / 16000 ms (live multitrack shape). */
    private fun threeTrackChapters() = listOf(
        chapter("ch1", position = 1, startOffsetMs = 0, durationMs = 8000),
        chapter("ch2", position = 2, startOffsetMs = 8000, durationMs = 8000),
        chapter("ch3", position = 3, startOffsetMs = 16000, durationMs = 8000),
    )

    private fun chapter(
        id: String,
        position: Int,
        startOffsetMs: Long,
        durationMs: Long?,
    ) = Chapter(
        id = id,
        bookId = "li",
        bookSource = BookSource.ABS_SERVER,
        position = position,
        title = id,
        audioUrl = "/file/$id",
        durationMs = durationMs,
        startOffsetMs = startOffsetMs,
    )

    private fun server(seconds: Double, lastUpdate: Long? = 1_000L, finished: Boolean = false) =
        AbsProgress(
            libraryItemId = "li",
            currentTime = seconds,
            isFinished = finished,
            lastUpdate = lastUpdate,
        )

    // ------------------------------------------------------------------
    // Merge rule: server lastUpdate vs local updatedAt (DESIGN).
    // ------------------------------------------------------------------

    @Test
    fun missingServerRecordKeepsTheLocalPosition() {
        assertNull(serverResumePositionMs(1_000L, null))
    }

    @Test
    fun serverWithNewerLastUpdateWins() {
        assertEquals(9_000L, serverResumePositionMs(1_000L, server(9.0, lastUpdate = 2_000L)))
    }

    @Test
    fun localWithNewerUpdatedAtWins() {
        assertNull(serverResumePositionMs(7_000L, server(9.0, lastUpdate = 1_000L)))
    }

    @Test
    fun equalTimestampsPreferTheServer() {
        assertEquals(9_000L, serverResumePositionMs(1_000L, server(9.0, lastUpdate = 1_000L)))
    }

    @Test
    fun missingTimestampsOnEitherSidePreferTheServer() {
        // No server lastUpdate recorded (older servers).
        assertEquals(9_000L, serverResumePositionMs(7_000L, server(9.0, lastUpdate = null)))
        // No local row at all.
        assertEquals(4_000L, serverResumePositionMs(null, server(4.0, lastUpdate = 1_000L)))
    }

    @Test
    fun finishedServerRecordNeverWins() {
        assertNull(serverResumePositionMs(1_000L, server(20.0, finished = true)))
    }

    @Test
    fun zeroServerTimeNeverWins() {
        assertNull(serverResumePositionMs(1_000L, server(0.0)))
    }

    /** The recorded live progress record parses with its lastUpdate stamp. */
    @Test
    fun recordedLiveProgressParsesWithLastUpdate() {
        val body = File("src/test/fixtures/abs/live/progress_get.json").readText()
        val progress = json.decodeFromString(AbsProgress.serializer(), body)
        assertEquals(4.2, progress.currentTime, 1e-9)
        assertEquals(1796715102175L, progress.lastUpdate)
    }

    /** The recorded live progress LIST parses through the real client stack. */
    @Test
    fun recordedLiveProgressListParsesThroughTheHarness() = runTest {
        // The recorded probe wraps the array under mediaProgress; the endpoint
        // itself returns the bare array (as the client parses it).
        val fixture = json.parseToJsonElement(
            File("src/test/fixtures/abs/live/progress_get_all.json").readText(),
        ).jsonObject
        AbsMockHarness().use { harness ->
            harness.enqueueJson(fixture["mediaProgress"]!!.toString())
            val all = harness.client.progressAll()
            assertEquals("/api/me/progress", harness.takePath())
            assertEquals(1, all.size)
            assertEquals(4.2, all.single().currentTime, 1e-9)
            assertEquals(1796715102175L, all.single().lastUpdate)
        }
    }

    // ------------------------------------------------------------------
    // Mapping, server position -> (chapter index, offset).
    // ------------------------------------------------------------------

    @Test
    fun positionInsideTrackTwoMapsToTrackTwoWithItsOffset() {
        val (index, offsetMs) = mapBookPositionToChapter(threeTrackChapters(), 10_000L)
        assertEquals(1, index) // track 2
        assertEquals(2_000L, offsetMs)
    }

    @Test
    fun boundaryAtATrackStartLandsOnThatTrack() {
        val (index, offsetMs) = mapBookPositionToChapter(threeTrackChapters(), 16_000L)
        assertEquals(2, index) // exactly track 3's start
        assertEquals(0L, offsetMs)
    }

    @Test
    fun boundaryAtTheSecondTrackStartLandsOnTrackTwo() {
        val (index, offsetMs) = mapBookPositionToChapter(threeTrackChapters(), 8_000L)
        assertEquals(1, index)
        assertEquals(0L, offsetMs)
    }

    @Test
    fun positionBeforeTheFirstBoundaryStaysInTrackOne() {
        val (index, offsetMs) = mapBookPositionToChapter(threeTrackChapters(), 4_200L)
        assertEquals(0, index)
        assertEquals(4_200L, offsetMs)
    }

    @Test
    fun lastChapterOffsetClampsToTheChapterDuration() {
        val (index, offsetMs) = mapBookPositionToChapter(threeTrackChapters(), 99_000L)
        assertEquals(2, index)
        assertEquals(7_999L, offsetMs) // duration - 1: never past the book's end
    }

    @Test
    fun unknownDurationsLeaveThePositionWithTheFirstChapter() {
        val noDurations = listOf(
            chapter("ch1", position = 1, startOffsetMs = 0, durationMs = null),
            chapter("ch2", position = 2, startOffsetMs = 0, durationMs = null),
        )
        val (index, offsetMs) = mapBookPositionToChapter(noDurations, 30_000L)
        assertEquals(0, index)
        assertEquals(30_000L, offsetMs)
    }

    @Test
    fun emptyChapterListKeepsTheRawPosition() {
        val (index, offsetMs) = mapBookPositionToChapter(emptyList(), 12_000L)
        assertEquals(0, index)
        assertEquals(12_000L, offsetMs)
    }

    // ------------------------------------------------------------------
    // The reporter's coordinates: chapter start offset + position, book
    // duration (pure half; the wiring is proven end to end in
    // PlaybackServiceIntegrationTest).
    // ------------------------------------------------------------------

    @Test
    fun reportCoordinatesAreBookAbsoluteInsideTrackTwo() {
        val chapters = listOf(
            entity("ch1", position = 1, startOffsetMs = 0, durationMs = 8000),
            entity("ch2", position = 2, startOffsetMs = 8000, durationMs = 8000),
            entity("ch3", position = 3, startOffsetMs = 16000, durationMs = 8000),
        )
        val (absoluteMs, bookDurationMs) =
            org.readaloud.app.service.absReportCoordinates(chapters, "ch2", 1_000L)
        assertEquals(9_000L, absoluteMs) // 8000 offset + 1000 position
        assertEquals(24_000L, bookDurationMs)
    }

    @Test
    fun reportCoordinatesWithoutChaptersFallBackToTheRawPositionAndUnknownDuration() {
        val (absoluteMs, bookDurationMs) =
            org.readaloud.app.service.absReportCoordinates(emptyList(), "ch2", 1_000L)
        assertEquals(1_000L, absoluteMs)
        assertNull(bookDurationMs) // M16: unknown duration, never "finished"
    }

    private fun entity(
        id: String,
        position: Int,
        startOffsetMs: Long,
        durationMs: Long?,
    ) = org.readaloud.app.data.local.db.entity.ChapterEntity(
        id = id,
        bookId = "li",
        bookSource = BookSource.ABS_SERVER.name,
        position = position,
        title = id,
        audioUrl = "/file/$id",
        durationMs = durationMs,
        startOffsetMs = startOffsetMs,
    )
}
