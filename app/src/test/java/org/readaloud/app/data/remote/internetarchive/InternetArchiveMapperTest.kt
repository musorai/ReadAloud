// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.internetarchive

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.remote.internetarchive.dto.IAMetadata
import org.readaloud.app.data.remote.internetarchive.dto.IAMetadataResponse
import org.readaloud.app.data.remote.internetarchive.dto.IASearchResponse
import org.readaloud.app.data.remote.internetarchive.dto.iaJoined
import org.readaloud.app.data.remote.internetarchive.dto.trackInt
import org.readaloud.app.domain.model.BookSource

/**
 * Mapper tests against RECORDED LIVE FIXTURES (app/src/test/fixtures/internetarchive/,
 * recorded 2026-12-06). These are the contract for the IA response shapes; if the
 * API changes, re-record and watch this fail. H32/F6.2: identity fields arrive as
 * string-OR-array; the array shapes are fixtures too, never assumptions.
 */
class InternetArchiveMapperTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    private fun searchFixture() = json.decodeFromString<IASearchResponse>(
        File("src/test/fixtures/internetarchive/ia_search_librivoxaudio.json").readText(),
    )

    private fun multivaluedFixture() = json.decodeFromString<IASearchResponse>(
        File("src/test/fixtures/internetarchive/ia_search_multivalued.json").readText(),
    )

    private fun metadataFixture() = json.decodeFromString<IAMetadataResponse>(
        File("src/test/fixtures/internetarchive/ia_metadata_verwandlung.json").readText(),
    )

    private fun multitrackFixture() = json.decodeFromString<IAMetadataResponse>(
        File("src/test/fixtures/internetarchive/ia_metadata_multitrack.json").readText(),
    )

    @Test
    fun `search doc maps to book with normalised language and numeric year`() {
        val doc = searchFixture().response.docs.first()
        val book = doc.toBook()
        assertEquals(BookSource.INTERNET_ARCHIVE, book.source)
        assertEquals(doc.identifier, book.id)
        // language "eng" normalises to tag "en" with the native 639-2 retained.
        assertEquals("en", book.language)
        assertEquals("eng", book.languageNative)
        assertEquals(doc.creator.iaJoined(), book.author)
        // advancedsearch returns year as a JSON number; parsed leniently.
        assertEquals(2025, book.publishedYear)
        assertTrue(book.coverUrl!!.contains(doc.identifier))
    }

    @Test
    fun `multi-valued fields flatten to display strings and addedAt comes from publicdate`() {
        // H32/F6.2: IA catalogues title/creator/language as string OR array.
        val (multi, plain) = multivaluedFixture().response.docs
        val book = multi.toBook()
        assertEquals("A Multi Title, A Multi Title (Alternate)", book.title)
        assertEquals("Anna Author, Bob Narrator", book.author)
        // The FIRST parseable 639-2 code sets the language; both variants are
        // the same language anyway (M7's reason for the OR list).
        assertEquals("de", book.language)
        assertEquals("ger", book.languageNative)
        assertEquals(2019, book.publishedYear)
        // F6.7/B18: publicdate is the catalogue addition date, epoch millis UTC.
        assertEquals(
            java.time.LocalDate.parse("2019-04-01")
                .atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
            book.addedAt,
        )
        // An ISO instant with T and Z parses to the same date.
        val plainBook = plain.toBook()
        assertEquals(
            java.time.LocalDate.parse("2021-11-15")
                .atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(),
            plainBook.addedAt,
        )
        assertEquals(2021, plainBook.publishedYear) // year as a STRING parses too
    }

    @Test
    fun `metadata maps to details with only audio chapters from the preferred tier`() {
        val details = metadataFixture().toBookDetails()
        assertEquals("Die Verwandlung", details.book.title)
        assertEquals("Franz Kafka", details.book.author)
        assertEquals("de", details.book.language)
        assertEquals("deu", details.book.languageNative)
        // The German recording has 3 chapters; the 64Kbps MP3 tier is preferred and
        // derivatives (PNG, ZIP, OCR, Spectrogram, M3U, ...) are excluded.
        assertEquals(3, details.chapters.size)
        details.chapters.forEachIndexed { i, ch ->
            assertEquals(i + 1, ch.position)
            assertEquals(BookSource.INTERNET_ARCHIVE, ch.bookSource)
            assertTrue(ch.audioUrl.startsWith("https://archive.org/download/verwandlung_mw_0811_librivox/"))
            assertNotNull(ch.durationMs)
        }
    }

    @Test
    fun `mpeg-4 audio items map chapters with encoded urls`() {
        // Field report: "The Hobbit BBC4 Radio Drama" (the-hobbit-bbc4-radio-drama)
        // mapped to ZERO chapters - IA's format name for m4a ("MPEG-4 Audio") was
        // outside the allowlist, so play silently kept the previous book and
        // downloads queued nothing. The recorded fixture is the item's live
        // metadata (2026-12-07).
        val details = json.decodeFromString<IAMetadataResponse>(
            File("src/test/fixtures/internetarchive/ia_metadata_hobbit_bbc4.json").readText(),
        ).toBookDetails()
        assertEquals(8, details.chapters.size)
        details.chapters.forEachIndexed { i, ch ->
            assertEquals(i + 1, ch.position)
            // Episode order survives the sort (E1..E8).
            assertTrue("episode order: ${ch.title}", ch.title.contains("E${i + 1} "))
            // The URL is percent-encoded: the file names carry spaces.
            assertTrue(ch.audioUrl.contains("%20"))
            assertFalse("raw space in URL: ${ch.audioUrl}", ch.audioUrl.contains(" "))
            assertNotNull(ch.durationMs)
        }
        // The covers and derivatives stay out.
        assertTrue(details.chapters.none { it.audioUrl.contains(".png") })
        assertTrue(details.chapters.none { it.audioUrl.contains("sqlite") })
    }

    @Test
    fun `chapters follow the item's track field with a natural-name fallback`() {
        // M6: "chapter10" sorts AFTER "chapter2" - numeric runs compare
        // numerically, and the item's own `track` field wins when present.
        val details = multitrackFixture().toBookDetails()
        val names = details.chapters.map { it.title }
        assertEquals(
            listOf("tracktest_1_chapter1_64kb", "tracktest_2_chapter2_64kb", "tracktest_10_chapter10_64kb"),
            names,
        )
    }

    @Test
    fun `derivative files never become chapters`() {
        val details = metadataFixture().toBookDetails()
        // No chapter URL should point at a non-audio derivative.
        details.chapters.forEach { ch ->
            assertTrue(
                "unexpected chapter file: ${ch.audioUrl}",
                ch.audioUrl.endsWith(".mp3") || ch.audioUrl.endsWith(".ogg") ||
                    ch.audioUrl.endsWith(".m4b") || ch.audioUrl.endsWith(".opus"),
            )
        }
    }

    @Test
    fun `a blank response identifier falls back to the requested id (M8)`() {
        val response = IAMetadataResponse(
            metadata = IAMetadata(identifier = "", title = null, creator = null),
            files = emptyList(),
        )
        val details = response.toBookDetails(requestedId = "requested-id-42")
        assertEquals("requested-id-42", details.book.id)
        assertTrue(details.book.coverUrl!!.contains("requested-id-42"))
    }

    @Test
    fun `an unparseable publicdate leaves addedAt null`() {
        assertNull(parseIaDate("not a date"))
        assertNull(parseIaDate(""))
    }

    @Test
    fun `track reads the position before a slash (M12)`() {
        // Review round 2, item 12: IA writes "3/12" (3 of 12) - the position
        // is the part BEFORE the slash; a plain toIntOrNull would fail.
        assertEquals(3, org.readaloud.app.data.remote.internetarchive.dto.IAFile(
            name = "x.mp3", format = "64Kbps MP3", track = "3/12",
        ).trackInt())
        assertEquals(7, org.readaloud.app.data.remote.internetarchive.dto.IAFile(
            name = "x.mp3", format = "64Kbps MP3", track = "7",
        ).trackInt())
        assertNull(org.readaloud.app.data.remote.internetarchive.dto.IAFile(
            name = "x.mp3", format = "64Kbps MP3", track = null,
        ).trackInt())
    }
}
