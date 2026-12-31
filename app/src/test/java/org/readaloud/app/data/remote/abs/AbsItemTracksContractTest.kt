// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.di.NetworkModule
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter

/**
 * C6 CONTRACT TESTS against the live fixtures recorded from
 * Audiobookshelf 2.38.0 (`app/src/test/fixtures/abs/live/`):
 *
 * - `item_*_default.json`: `GET /api/items/:id` WITHOUT `?expanded=1` has NO
 *   `media.tracks`, only `media.audioFiles` (plus `media.chapters`). This is
 *   the critical finding: a tracks-only reader saw every ABS book as one
 *   chapter at file/0 and playback failed.
 * - `item_*_expanded.json`: WITH `?expanded=1` `media.tracks` appears with
 *   `index`, `ino`, `title`, `duration`, `startOffset`, `contentUrl`,
 *   `mimeType`, `codec`, `metadata`.
 *
 * The mapper must produce the same chapters from both shapes (ids
 * `<itemId>-<ino>`, titles, file URLs), and parse `media.chapters` for the
 * playback/progress work (F3.7).
 */
class AbsItemTracksContractTest {
    /** The production Json config (NetworkModule), not a test-only one. */
    private val json: Json = NetworkModule.provideJson()

    private fun fixture(name: String) = File("src/test/fixtures/abs/live/$name").readText()

    private fun parse(name: String): AbsItem =
        json.decodeFromString(AbsItem.serializer(), fixture(name))

    private fun chapters(item: AbsItem): List<Chapter> =
        AbsChapterMapper.chapters(item) { ino -> "/api/items/${item.id}/file/$ino" }

    // ------------------------------------------------------------------
    // The C6 premise: default responses have no tracks, but audio files.
    // ------------------------------------------------------------------

    @Test
    fun defaultMultitrackResponseHasNoTracksButAudioFiles() {
        val item = parse("item_multitrack_default.json")
        assertTrue("C6 premise: default response must have no tracks", item.media?.tracks.isNullOrEmpty())
        assertEquals(3, item.media?.audioFiles?.size)
        // media.chapters IS present without expanded (kept for F3.7).
        assertEquals(3, item.media?.chapters?.size)
    }

    @Test
    fun defaultM4bResponseHasNoTracksButAudioFiles() {
        val item = parse("item_m4b_default.json")
        assertTrue(item.media?.tracks.isNullOrEmpty())
        assertEquals(1, item.media?.audioFiles?.size)
        assertEquals(3, item.media?.chapters?.size)
    }

    // ------------------------------------------------------------------
    // Expanded responses: the track model fields the fixtures show.
    // ------------------------------------------------------------------

    @Test
    fun expandedMultitrackResponseModelsTrackFields() {
        val item = parse("item_multitrack_expanded.json")
        val tracks = item.media?.tracks.orEmpty()
        assertEquals(3, tracks.size)
        // ino arrives as a STRING on the server ("34") and stays a string end
        // to end (A4: NFS/SMB/Windows inodes can exceed 64 bits or be
        // non-numeric); index is 1-based; startOffset/duration are seconds.
        val first = tracks.first()
        assertEquals("34", first.ino)
        assertEquals(1, first.index)
        assertEquals("Track 1.mp3", first.title)
        assertEquals(8.0, first.duration!!, 1e-9)
        assertEquals(0.0, first.startOffset!!, 1e-9)
        assertEquals("/api/items/${item.id}/file/34", first.contentUrl)
        assertEquals("audio/mpeg", first.mimeType)
        assertEquals("mp3", first.codec)
        assertEquals("Track 1.mp3", first.metadata?.filename)
        assertEquals(32761L, first.metadata?.size)
        // startOffset counts up across the tracks (F3.7's progress coordinates).
        assertEquals(8.0, tracks[1].startOffset!!, 1e-9)
        assertEquals(16.0, tracks[2].startOffset!!, 1e-9)
    }

    @Test
    fun expandedM4bResponseIsOneTrackWithEmbeddedChapters() {
        val item = parse("item_m4b_expanded.json")
        val tracks = item.media?.tracks.orEmpty()
        assertEquals(1, tracks.size)
        assertEquals("41", tracks.first().ino)
        assertEquals(24.0, tracks.first().duration!!, 1e-9)
        assertEquals(0.0, tracks.first().startOffset!!, 1e-9)
        // F3.7: the single chapter carries the whole duration and offset 0.
        val chapter = chapters(item).single()
        assertEquals(24_000L, chapter.durationMs)
        assertEquals(0L, chapter.startOffsetMs)
        // F3.7 (done): the embedded chapters are kept available on the model;
        // the player's progress coordinates come from the track offsets and
        // durations above.
        assertEquals(
            listOf("Part One", "Part Two", "Part Three"),
            item.media?.chapters?.map { it.title },
        )
    }

    // ------------------------------------------------------------------
    // Chapter contract: identical ids/titles/URLs from both shapes.
    // ------------------------------------------------------------------

    @Test
    fun multitrackChaptersFromDefaultFallBackToAudioFiles() {
        val item = parse("item_multitrack_default.json")
        val chapters = chapters(item)
        assertEquals(3, chapters.size)
        // F3.7: the fallback chapters carry durations and ACCUMULATED start
        // offsets (0 / 8000 / 16000 ms — the files are 8s each).
        assertEquals(listOf(0L, 8_000L, 16_000L), chapters.map { it.startOffsetMs })
        assertEquals(listOf(8_000L, 8_000L, 8_000L), chapters.map { it.durationMs })
        assertEquals(
            listOf(
                Chapter(
                    id = "${item.id}-34",
                    bookId = item.id,
                    bookSource = BookSource.ABS_SERVER,
                    position = 1,
                    title = "Track 1",
                    audioUrl = "/api/items/${item.id}/file/34",
                    durationMs = 8_000,
                    startOffsetMs = 0,
                ),
                Chapter(
                    id = "${item.id}-35",
                    bookId = item.id,
                    bookSource = BookSource.ABS_SERVER,
                    position = 2,
                    title = "Track 2",
                    audioUrl = "/api/items/${item.id}/file/35",
                    durationMs = 8_000,
                    startOffsetMs = 8_000,
                ),
                Chapter(
                    id = "${item.id}-36",
                    bookId = item.id,
                    bookSource = BookSource.ABS_SERVER,
                    position = 3,
                    title = "Track 3",
                    audioUrl = "/api/items/${item.id}/file/36",
                    durationMs = 8_000,
                    startOffsetMs = 16_000,
                ),
            ),
            chapters,
        )
    }

    @Test
    fun multitrackChaptersFromExpandedMatchTheFallback() {
        val expanded = chapters(parse("item_multitrack_expanded.json"))
        val default = chapters(parse("item_multitrack_default.json"))
        assertEquals(
            "expanded tracks and the audioFiles fallback must agree on ids, titles and URLs",
            default,
            expanded,
        )
    }

    @Test
    fun m4bChaptersFromBothShapesAreOneStableFileChapter() {
        val expanded = chapters(parse("item_m4b_expanded.json"))
        val default = chapters(parse("item_m4b_default.json"))
        assertEquals(1, expanded.size)
        assertEquals(default, expanded)
        val chapter = expanded.first()
        assertEquals("cffe89d9-f11b-474e-a0e1-ad48c790afd5-41", chapter.id)
        assertEquals("Chaptered Book", chapter.title)
        assertEquals(
            "/api/items/cffe89d9-f11b-474e-a0e1-ad48c790afd5/file/41",
            chapter.audioUrl,
        )
        assertEquals(1, chapter.position)
        assertEquals(BookSource.ABS_SERVER, chapter.bookSource)
    }

    /** A5: excluded/invalid audio files stay on the list but are NOT chapters. */
    @Test
    fun audioFileFallbackSkipsExcludedAndInvalidFiles() {
        // Fixture variant: Track 2 (ino 35) carries exclude: true.
        val item = parse("item_multitrack_default_excluded.json")
        val files = item.media?.audioFiles.orEmpty()
        assertEquals(3, files.size) // the server still lists all three
        val chapters = chapters(item)
        assertEquals(2, chapters.size)
        assertEquals(listOf("Track 1", "Track 3"), chapters.map { it.title })
        assertEquals(listOf("${item.id}-34", "${item.id}-36"), chapters.map { it.id })
        assertEquals(listOf(1, 2), chapters.map { it.position })

        // The `invalid` flag filters the same way (Track 2 stays excluded).
        val invalidVariant = item.copy(
            media = item.media?.copy(
                audioFiles = item.media.audioFiles!!.map { if (it.ino == "36") it.copy(invalid = true) else it },
            ),
        )
        assertEquals(listOf("Track 1"), chapters(invalidVariant).map { it.title })
    }

    /**
     * F3.7 review MAJOR-1: once ONE duration is unknown, every LATER offset is
     * unknown too (0) — an offset like 8000+8000 past an unknown 8s would
     * corrupt the progress coordinates (a 7.5s position in file 2 would look
     * like 15.5/16s = finished).
     */
    @Test
    fun unknownDurationInTheMiddleLeavesLaterOffsetsUnknown() {
        val item = parse("item_multitrack_default.json").let { base ->
            base.copy(
                media = base.media?.copy(
                    audioFiles = listOf(
                        base.media.audioFiles!![0], // 8s, known
                        base.media.audioFiles!![1].copy(duration = null), // unknown
                        base.media.audioFiles!![2], // 8s, known
                    ),
                ),
            )
        }
        val chapters = chapters(item)
        assertEquals(listOf(0L, 8_000L, 0L), chapters.map { it.startOffsetMs })
        assertEquals(listOf(8_000L, null, 8_000L), chapters.map { it.durationMs })
    }

    /** An unknown LAST duration keeps the earlier (known) offsets. */
    @Test
    fun unknownLastDurationKeepsEarlierOffsets() {
        val item = parse("item_multitrack_default.json").let { base ->
            base.copy(
                media = base.media?.copy(
                    audioFiles = listOf(
                        base.media.audioFiles!![0],
                        base.media.audioFiles!![1],
                        base.media.audioFiles!![2].copy(duration = null),
                    ),
                ),
            )
        }
        val chapters = chapters(item)
        assertEquals(listOf(0L, 8_000L, 16_000L), chapters.map { it.startOffsetMs })
        assertEquals(listOf(8_000L, 8_000L, null), chapters.map { it.durationMs })
    }

    /** A4: an inode beyond Long (or non-numeric) must not fail the item. */
    @Test
    fun hugeAndNonNumericInosStayStringsEndToEnd() {
        val item = parse(
            "item_multitrack_default.json",
        ).let { base ->
            base.copy(
                media = base.media?.copy(
                    tracks = null,
                    audioFiles = listOf(
                        base.media.audioFiles!!.first().copy(ino = "99999999999999999999"),
                        base.media.audioFiles!!.last().copy(ino = "nfs-inode-abc"),
                    ),
                ),
            )
        }
        val chapters = chapters(item)
        assertEquals(2, chapters.size)
        assertEquals("${item.id}-99999999999999999999", chapters[0].id)
        assertEquals("/api/items/${item.id}/file/99999999999999999999", chapters[0].audioUrl)
        assertEquals("${item.id}-nfs-inode-abc", chapters[1].id)
        assertEquals("/api/items/${item.id}/file/nfs-inode-abc", chapters[1].audioUrl)
    }

    /**
     * The series memberships arrive in TWO shapes (A-transforming serializer
     * review nit): an array in item details, a single old-format object in the
     * series-filtered items response; the serializer coerces the object, and
     * an absent field stays null.
     */
    @Test
    fun metadataSeriesParsesObjectArrayAndNull() {
        val objectShape = json.decodeFromString(
            AbsItem.serializer(),
            """{"id":"i1","media":{"metadata":{"title":"T","series":{"id":"s1","name":"Saga","sequence":"2"}}}}""",
        )
        assertEquals(
            listOf(AbsSeriesLink(id = "s1", name = "Saga", sequence = "2")),
            objectShape.media?.metadata?.series,
        )
        val arrayShape = json.decodeFromString(
            AbsItem.serializer(),
            """{"id":"i2","media":{"metadata":{"title":"T","series":[{"id":"s1","name":"Saga","sequence":"2"},{"id":"s2","name":"Saga B","sequence":"5"}]}}}""",
        )
        assertEquals(2, arrayShape.media?.metadata?.series?.size)
        val noSeries = json.decodeFromString(
            AbsItem.serializer(),
            """{"id":"i3","media":{"metadata":{"title":"T"}}}""",
        )
        assertNull(noSeries.media?.metadata?.series)
    }

    @Test
    fun audioFileFallbackOrdersByIndex() {
        val item = parse("item_multitrack_default.json")
        val shuffled = item.copy(
            media = item.media?.copy(audioFiles = item.media.audioFiles!!.reversed()),
        )
        assertEquals(
            listOf("Track 1", "Track 2", "Track 3"),
            chapters(shuffled).map { it.title },
        )
    }

    /**
     * The NIT: a track without an ino cannot produce a usable id or file URL
     * ("file/" and "<id>-") — it is skipped, and when nothing usable remains
     * the audioFiles fallback applies.
     */
    @Test
    fun tracksWithoutAnInoAreSkippedAndTheFallbackStillApplies() {
        val item = parse("item_multitrack_default.json")
        val withBlankInoTracks = item.copy(
            media = item.media?.copy(
                tracks = item.media.audioFiles!!.map {
                    AbsTrack(index = it.index, ino = "", title = it.metadata?.filename)
                },
                audioFiles = item.media.audioFiles,
            ),
        )
        // No usable track -> the audioFiles fallback produces the SAME chapters.
        assertEquals(chapters(item), chapters(withBlankInoTracks))

        // One usable track + one blank: only the usable one becomes a chapter.
        val mixed = item.copy(
            media = item.media?.copy(
                tracks = listOf(
                    AbsTrack(index = 1, ino = "34", title = "Track 1.mp3"),
                    AbsTrack(index = 2, ino = "", title = "broken.mp3"),
                ),
            ),
        )
        val mixedChapters = chapters(mixed)
        assertEquals(1, mixedChapters.size)
        assertEquals("${item.id}-34", mixedChapters.first().id)
    }

    // ------------------------------------------------------------------
    // The old broken path stays only as the defensive last resort.
    // ------------------------------------------------------------------

    @Test
    fun itemWithoutTracksAndAudioFilesStillYieldsOneDefensiveChapter() {
        val item = AbsItem(
            id = "lonely",
            media = AbsMedia(metadata = AbsMetadata(title = "Only Book")),
        )
        val chapters = chapters(item)
        assertEquals(1, chapters.size)
        assertEquals("lonely-0", chapters.first().id)
        assertEquals("/api/items/lonely/file/0", chapters.first().audioUrl)
        assertEquals("Only Book", chapters.first().title)
    }

    @Test
    fun mediaChaptersParsePositionsAndTitles() {
        val item = parse("item_multitrack_default.json")
        val chapter = requireNotNull(item.media?.chapters?.first())
        assertEquals(0, chapter.id)
        assertEquals(0.0, chapter.start!!, 1e-9)
        assertEquals(8.0, chapter.end!!, 1e-9)
        assertEquals("Clockwork Hour Track 1", chapter.title)
    }
}
