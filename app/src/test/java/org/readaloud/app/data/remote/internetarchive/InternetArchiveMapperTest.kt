package org.readaloud.app.data.remote.internetarchive

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.remote.internetarchive.dto.IAMetadataResponse
import org.readaloud.app.data.remote.internetarchive.dto.IASearchResponse
import org.readaloud.app.domain.model.BookSource

/**
 * Mapper tests against RECORDED LIVE FIXTURES (app/src/test/fixtures/internetarchive/,
 * recorded 2026-12-06). These are the contract for the IA response shapes; if the
 * API changes, re-record and watch this fail.
 */
class InternetArchiveMapperTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    private fun searchFixture() = json.decodeFromString<IASearchResponse>(
        File("src/test/fixtures/internetarchive/ia_search_librivoxaudio.json").readText(),
    )

    private fun metadataFixture() = json.decodeFromString<IAMetadataResponse>(
        File("src/test/fixtures/internetarchive/ia_metadata_verwandlung.json").readText(),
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
        assertEquals(doc.creator, book.author)
        // advancedsearch returns year as a JSON number; parsed leniently.
        assertEquals(2025, book.publishedYear)
        assertTrue(book.coverUrl!!.contains(doc.identifier))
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
            // Episode order survives the name sort (E1..E8).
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
}