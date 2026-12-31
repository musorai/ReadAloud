// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals(1798644656815L, progress.lastUpdate)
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
        val (absoluteMs, bookDurationMs, inFirstChapter) =
            org.readaloud.app.service.absReportCoordinates(chapters, "ch2", 1_000L)
        assertEquals(9_000L, absoluteMs) // 8000 offset + 1000 position
        assertEquals(24_000L, bookDurationMs)
        assertEquals(false, inFirstChapter)
    }

    @Test
    fun reportCoordinatesWithoutChaptersFallBackToTheRawPositionAndUnknownDuration() {
        val (absoluteMs, bookDurationMs, inFirstChapter) =
            org.readaloud.app.service.absReportCoordinates(emptyList(), "ch2", 1_000L)
        assertEquals(1_000L, absoluteMs)
        assertNull(bookDurationMs) // M16: unknown duration, never "finished"
        assertEquals(false, inFirstChapter)
    }

    /**
     * Review MAJOR-1: ONE unknown duration makes the BOOK duration unknown
     * (offsets past it are untrusted) — the reporter then pushes only from
     * the FIRST chapter (whose offset is genuinely 0) and skips otherwise.
     */
    @Test
    fun unknownDurationMakesBookDurationUnknownAndLimitsPushesToTheFirstChapter() {
        val chapters = listOf(
            entity("ch1", position = 1, startOffsetMs = 0, durationMs = 8000),
            entity("ch2", position = 2, startOffsetMs = 8000, durationMs = null),
            entity("ch3", position = 3, startOffsetMs = 0, durationMs = 8000),
        )
        // Playing chapter two: the offset is untrusted past the unknown
        // duration -> the reporter SKIPS this push.
        val (_, bookDuration, inFirst) =
            org.readaloud.app.service.absReportCoordinates(chapters, "ch2", 1_000L)
        assertNull("the book duration must be unknown", bookDuration)
        assertEquals(false, inFirst)
        // Playing the first chapter: the push still goes out (offset is 0).
        val (absolute, durationFromFirst, inFirstThere) =
            org.readaloud.app.service.absReportCoordinates(chapters, "ch1", 1_500L)
        assertEquals(1_500L, absolute)
        assertNull(durationFromFirst)
        assertEquals(true, inFirstThere)
    }

    @Test
    fun allKnownDurationsKeepTheBookDurationAndAllowPushesEverywhere() {
        val chapters = listOf(
            entity("ch1", position = 1, startOffsetMs = 0, durationMs = 3000),
            entity("ch2", position = 2, startOffsetMs = 3000, durationMs = 3000),
        )
        val (absolute, bookDuration, inFirst) =
            org.readaloud.app.service.absReportCoordinates(chapters, "ch2", 1_000L)
        assertEquals(4_000L, absolute)
        assertEquals(6_000L, bookDuration)
        assertEquals(false, inFirst) // coordinates known -> pushes everywhere
    }

    // ------------------------------------------------------------------
    // Review MAJOR-2: RESUME vs EXPLICIT PICK (the saved local row decides).
    // ------------------------------------------------------------------

    private val savedRow = org.readaloud.app.domain.model.PlaybackPosition(
        bookId = "li",
        bookSource = BookSource.ABS_SERVER,
        chapterId = "ch2",
        positionMs = 1_000L,
        updatedAt = 5_000L,
    )

    @Test
    fun requestWithoutChapterIdIsAResume() {
        assertEquals(true, isResumeRequest(null, -1L, savedRow))
        assertEquals(true, isResumeRequest(null, -1L, null))
    }

    @Test
    fun requestReplayingTheSavedRowIsAResume() {
        assertEquals(true, isResumeRequest("ch2", 1_000L, savedRow))
    }

    @Test
    fun requestForADifferentChapterIsAnExplicitPick() {
        assertEquals(false, isResumeRequest("ch3", 1_000L, savedRow))
    }

    @Test
    fun requestForADifferentPositionIsAnExplicitPick() {
        assertEquals(false, isResumeRequest("ch2", 2_000L, savedRow))
    }

    @Test
    fun requestWithChapterIdButNoSavedRowIsAnExplicitPick() {
        assertEquals(false, isResumeRequest("ch2", 1_000L, null))
    }

    /**
     * Review MAJOR-R1: when the server wins, its resumed chapter OVERRIDES the
     * replayed local chapter — a newer server position 2min into chapter 3
     * must start chapter 3, not chapter 1 at 2min. Without a server resume
     * the requested (local) chapter wins.
     */
    @Test
    fun serverResumeIndexOverridesTheReplayedLocalChapterIndex() {
        // Replay of the local row (ch1 -> index 0) + server wins with ch3.
        assertEquals(2, resolveStartIndex(0, 2))
        assertEquals(1, resolveStartIndex(0, 1))
    }

    @Test
    fun withoutAServerResumeTheRequestedChapterIndexWins() {
        assertEquals(0, resolveStartIndex(0, null))
        assertEquals(3, resolveStartIndex(3, null))
    }

    /**
     * Review MINOR-A: a mapped chapter with an UNKNOWN duration (not the
     * book's last) is not a usable start — Media3 would run past the offset
     * into chapter k+1 at 0:00. A known duration, or the last chapter, is.
     */
    @Test
    fun mappedStartIsRejectedWhenTheTargetDurationIsUnknownAndItIsNotTheLastChapter() {
        val chapters = listOf(
            chapter("ch1", position = 1, startOffsetMs = 0, durationMs = 8000),
            chapter("ch2", position = 2, startOffsetMs = 8000, durationMs = null),
            chapter("ch3", position = 3, startOffsetMs = 0, durationMs = 8000),
        )
        assertEquals(false, isUsableMappedStart(chapters, 1)) // unknown, not last
        assertTrue(isUsableMappedStart(chapters, 0)) // known duration
        assertTrue(isUsableMappedStart(chapters, 2)) // the book's last chapter
    }

    /** Review MAJOR-2: the newer-timestamp rule with a local row PRESENT. */
    @Test
    fun serverNewerWinsWithALocalRowPresent() {
        // local updatedAt 1000 < server lastUpdate 2000 -> the server wins.
        assertEquals(9_000L, serverResumePositionMs(1_000L, server(9.0, lastUpdate = 2_000L)))
    }

    @Test
    fun localNewerWinsWithALocalRowPresent() {
        // local updatedAt 7000 > server lastUpdate 1000 -> the local value stays.
        assertNull(serverResumePositionMs(7_000L, server(9.0, lastUpdate = 1_000L)))
    }

    /**
     * Review MINOR-4 + PR-0A: PATCH to the single-item endpoint with a FLAT
     * body; a KNOWN duration is sent; an UNKNOWN duration (null or 0) is
     * OMITTED (never sent as 0, which would overwrite the server's stored
     * duration); isFinished/libraryItemId/mediaProgress are never sent.
     */
    @Test
    fun progressPayloadOmitsAnUnknownDurationAndSendsAKnownOne() = runTest {
        AbsMockHarness().use { harness ->
            harness.enqueuePlainOk()
            harness.client.reportProgress("li", 4_000L, 24_000L)
            var request = harness.server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/me/progress/li", request.path)
            var obj = json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(setOf("currentTime", "duration"), obj.keys)
            assertEquals(4.0, obj["currentTime"]!!.jsonPrimitive.double, 1e-9)
            assertEquals(24.0, obj["duration"]!!.jsonPrimitive.double, 1e-9)
            assertTrue(!obj["currentTime"]!!.jsonPrimitive.isString)
            assertTrue(!obj["duration"]!!.jsonPrimitive.isString)
            assertTrue("isFinished" !in obj && "libraryItemId" !in obj && "ebookLocation" !in obj && "mediaProgress" !in obj)

            harness.enqueuePlainOk()
            harness.client.reportProgress("li", 4_000L, null)
            request = harness.server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/me/progress/li", request.path)
            obj = json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(setOf("currentTime"), obj.keys)
            assertEquals(4.0, obj["currentTime"]!!.jsonPrimitive.double, 1e-9)

            harness.enqueuePlainOk()
            harness.client.reportProgress("li", 4_000L, 0L)
            obj = json.parseToJsonElement(harness.server.takeRequest().body.readUtf8()).jsonObject
            assertEquals("zero duration is unknown and must be omitted", setOf("currentTime"), obj.keys)
        }
    }

    private fun AbsMockHarness.enqueuePlainOk() {
        server.enqueue(
            okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody("OK")
                .setHeader("Content-Type", "text/plain"),
        )
    }

    /** Ebook fields on newer ABS progress records decode cleanly alongside lastUpdate. */
    @Test
    fun progressRecordDecodesEbookFieldsAndKeepsDefaults() {
        val withEbook = json.decodeFromString(
            AbsProgress.serializer(),
            """{"libraryItemId":"li","currentTime":12.5,"duration":100.0,"isFinished":false,"lastUpdate":42,"ebookLocation":"epubcfi(/6/4)","ebookProgress":0.25}""",
        )
        assertEquals("epubcfi(/6/4)", withEbook.ebookLocation)
        assertEquals(0.25, withEbook.ebookProgress!!, 1e-9)
        assertEquals(42L, withEbook.lastUpdate)

        // Live audio fixture carries "ebookLocation": null and "ebookProgress": 0.
        val audioOnly = json.decodeFromString(
            AbsProgress.serializer(),
            File("src/test/fixtures/abs/live/progress_get.json").readText(),
        )
        assertNull(audioOnly.ebookLocation)
        assertEquals(0.0, audioOnly.ebookProgress!!, 1e-9)

        // A record with both fields absent falls back to the null defaults.
        val minimal = json.decodeFromString(
            AbsProgress.serializer(),
            """{"libraryItemId":"li","currentTime":4.2}""",
        )
        assertNull(minimal.ebookLocation)
        assertNull(minimal.ebookProgress)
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
