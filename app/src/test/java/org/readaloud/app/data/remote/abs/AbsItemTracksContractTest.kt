package org.readaloud.app.data.remote.abs

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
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
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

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
        // ino arrives as a STRING on the server ("34") and is coerced by the
        // lenient Json config; index is 1-based; startOffset/duration are seconds.
        val first = tracks.first()
        assertEquals(34L, first.ino)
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
        assertEquals(41L, tracks.first().ino)
        assertEquals(24.0, tracks.first().duration!!, 1e-9)
        assertEquals(0.0, tracks.first().startOffset!!, 1e-9)
        // The embedded chapters stay in media.chapters (F3.7 will map them).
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
        assertEquals(
            listOf(
                Chapter(
                    id = "${item.id}-34",
                    bookId = item.id,
                    bookSource = BookSource.ABS_SERVER,
                    position = 1,
                    title = "Track 1",
                    audioUrl = "/api/items/${item.id}/file/34",
                ),
                Chapter(
                    id = "${item.id}-35",
                    bookId = item.id,
                    bookSource = BookSource.ABS_SERVER,
                    position = 2,
                    title = "Track 2",
                    audioUrl = "/api/items/${item.id}/file/35",
                ),
                Chapter(
                    id = "${item.id}-36",
                    bookId = item.id,
                    bookSource = BookSource.ABS_SERVER,
                    position = 3,
                    title = "Track 3",
                    audioUrl = "/api/items/${item.id}/file/36",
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
