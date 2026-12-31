// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.knigavuhe

import java.io.File
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scraper tests against RECORDED LIVE FIXTURES (app/src/test/fixtures/
 * knigavuhe/, 2026-12-07), the Knigavuhe provider design 6 fixture rule. The
 * exclusion-relevant shapes are the point: paid books (Litres audiotrial
 * track URLs), intro-only pages (no track block) and playable pages (CDN
 * audio URLs).
 */
class KnigavuheScraperTest {

    private val scraper = KnigavuheScraper(
        // Parse-only tests never touch the network; the client is unused.
        KnigavuheHttpClient(KnigavuheHttpClient.BASE_URL, OkHttpClient()),
        Json { ignoreUnknownKeys = true },
    )

    private fun fixture(name: String) = File("src/test/fixtures/knigavuhe/$name").readText()

    // --- Search cards ---

    @Test
    fun searchCardsParseWithFullMetadata() {
        val cards = scraper.parseSearchCards(fixture("search_most_trolley.html"))
        assertEquals(8, cards.size)
        val main = cards.first { it.bookId == "most-trollejj" }
        assertEquals("Мост троллей", main.title)
        assertEquals("Терри Пратчетт", main.author)
        assertEquals("Фантастика и фэнтези", main.genre)
        assertEquals("Анастасия Боронос", main.narrator)
        assertEquals("ploskijj-mir", main.seriesId)
        assertEquals("Плоский мир", main.seriesName)
        assertEquals(22L * 60 * 1000, main.durationMs)
        assertTrue(main.coverUrl!!.contains("knigavuhe.org"))
        assertTrue(main.hasStatsBlock)
        assertFalse(main.paid)
        assertEquals("https://knigavuhe.org/book/most-trollejj/", main.url)
    }

    @Test
    fun introOnlyCardLacksTheStatsBlock() {
        // Recorded corpus: the intro-only book's card carries no stats blocks
        // (review finding 1 sample); the card filter uses this, validation is
        // the ground truth.
        val cards = scraper.parseSearchCards(fixture("search_gospodin_zima.html"))
        val intro = cards.first { it.bookId == "gospodin-zima" }
        assertFalse(intro.hasStatsBlock)
        val playable = cards.first { it.bookId == "zimnikh-del-master" }
        assertTrue(playable.hasStatsBlock)
    }

    @Test
    fun paidCardsAreDetectedAtCardLevel() {
        val cards = scraper.parseSearchCards(fixture("search_gospodin_zima.html"))
        val paid = cards.filter { it.paid }
        assertTrue("paid cards present in the fixture", paid.isNotEmpty())
        assertTrue(paid.all { it.bookId.isNotEmpty() })
        // Paid cards also lack the stats blocks in the recorded corpus.
        assertTrue(paid.all { !it.hasStatsBlock })
    }

    // --- Book pages: the playable ground truth ---

    @Test
    fun playableBookPageYieldsCdnTracks() {
        val page = scraper.parseBookPage(
            fixture("book_most_trolley.html"),
            "https://knigavuhe.org/book/most-trollejj/",
        )
        assertTrue(page.playable)
        assertEquals(3, page.tracks.size)
        // Aggregate rating: schema.org itemprop meta tags (Yandex plan:
        // rating/social-proof follow-up) - fixture carries 3.8 / 24.
        assertEquals(3.8, page.rating)
        assertEquals(24, page.ratingCount)
        val t0 = page.tracks[0]
        assertEquals(1647865L, t0.id)
        assertTrue(t0.url.startsWith("https://s12.knigavuhe.org/1/audio/28107/"))
        assertTrue(t0.url.endsWith(".mp3"))
        assertEquals(0, t0.error)
        assertEquals(367.2, t0.durationSec!!, 0.01) // duration_float wins over the rounded duration
        assertEquals("Мост троллей", page.title)
        assertEquals("Терри Пратчетт", page.author)
        assertEquals("Фантастика и фэнтези", page.genre)
        assertEquals("ploskijj-mir", page.seriesId)
        assertEquals("Плоский мир", page.seriesName)
        assertNotNull(page.addedAtMs) // "Добавлена: 24 августа 2020"
        // The series block leads with unlabelled sibling editions (verified
        // against the fixture), then the labelled series volumes.
        assertTrue(page.serieItems.isNotEmpty())
        assertEquals("most-trollejj-1", page.serieItems[0].bookSlug)
        assertNull(page.serieItems[0].positionLabel)
        val labelled = page.serieItems.filter { it.positionLabel != null }
        assertTrue(labelled.isNotEmpty())
        assertEquals("1.", labelled.first().positionLabel)
    }

    @Test
    fun paidBookPageIsNeverPlayable() {
        // Review finding 1: the paid page DOES embed a track block, but its
        // URL is a Litres audiotrial HTML landing page - the CDN pattern check
        // is what excludes it.
        val page = scraper.parseBookPage(
            fixture("book_paid.html"),
            "https://knigavuhe.org/paid/book/gospodin-soni/",
        )
        assertFalse(page.playable)
        assertTrue("the fixture embeds a track block", page.tracks.isNotEmpty())
        assertTrue(page.tracks.all { !it.url.contains("knigavuhe.org/1/audio") })
    }

    @Test
    fun introOnlyPageHasNoTracksAndIsNotPlayable() {
        val page = scraper.parseBookPage(
            fixture("book_intro_only.html"),
            "https://knigavuhe.org/book/gospodin-zima/",
        )
        assertFalse(page.playable)
        assertTrue(page.tracks.isEmpty())
        // Metadata still parses (the catalogue entry is real).
        assertNotNull(page.title)
    }

    @Test
    fun singleTrackBookIsPlayable() {
        val page = scraper.parseBookPage(
            fixture("book_single_track.html"),
            "https://knigavuhe.org/book/trollev-most-1/",
        )
        assertTrue(page.playable)
        assertEquals(1, page.tracks.size)
        assertEquals(1554.0, page.tracks[0].durationSec!!, 1.0)
    }

    // --- Series, RSS, genres ---

    @Test
    fun seriesPageCarriesVerbatimPositionLabels() {
        // Review finding 3: the listing IS numbered (bookitem_serie_index),
        // including fractional labels; the rev-1 premise was wrong.
        val items = scraper.parseSeriesItems(fixture("series_ploskijj_mir.html"))
        assertEquals(45, items.size) // 44 labelled + the unlabelled story collection
        assertEquals("1.", items.first().positionLabel)
        assertTrue(items.any { it.positionLabel == "4.1." })
        assertTrue(items.any { it.positionLabel == "13.1." })
        assertEquals("41.", items[items.size - 2].positionLabel)
        // The unlabelled entry keeps a null position: unknown order is never
        // invented (design 4), and the anthology stays a separate listing row.
        val unlabelled = items.filter { it.positionLabel == null }
        assertEquals(1, unlabelled.size)
        assertEquals("5098-ploskijj-mir", unlabelled[0].bookSlug)
        assertTrue(items.all { it.bookSlug.isNotEmpty() })
    }

    @Test
    fun rssItemsParseWithAuthorTitleSplit() {
        val items = scraper.parseRss(fixture("rss.xml"))
        assertEquals(20, items.size)
        val first = items.first()
        assertTrue(first.bookUrl.contains("/book/"))
        assertTrue(first.rawTitle.contains(" - "))
        assertNotNull(first.publishedAtMs)
    }

    @Test
    fun genreIndexYieldsTheStaticVocabulary() {
        val genres = scraper.parseGenresIndex(fixture("genres_index.html"))
        assertEquals(23, genres.size)
        assertTrue(genres.any { it.slug == "fantastika" && it.label == "Фантастика и фэнтези" })
        assertTrue(genres.size == genres.map { it.slug }.toSet().size)
    }

    // --- Value parsing ---

    @Test
    fun durationTextParsesRussianForms() {
        assertEquals(22L * 60_000, KnigavuheScraper.parseDurationText("22 минуты"))
        assertEquals(45L * 60_000, KnigavuheScraper.parseDurationText("45 минут"))
        assertEquals(60L * 60_000, KnigavuheScraper.parseDurationText("1 час"))
        assertEquals((11 * 3600 + 49 * 60) * 1000L, KnigavuheScraper.parseDurationText("11 часов 49 минут"))
        assertNull(KnigavuheScraper.parseDurationText(null))
        assertNull(KnigavuheScraper.parseDurationText("бесплатно"))
    }

    @Test
    fun russianDateParsesIndependentlyOfTheDeviceZone() {
        // F8.3/H24 (review round, minor 12): the parse pins Europe/Moscow, so
        // the SAME millis come out whatever zone the device sits in.
        val moscow = java.util.TimeZone.getTimeZone("Europe/Moscow")
        val expected = java.util.Calendar.getInstance(moscow).apply {
            clear()
            set(2020, java.util.Calendar.AUGUST, 24, 0, 0, 0)
        }.timeInMillis
        val original = java.util.TimeZone.getDefault()
        try {
            for (zone in listOf("America/Los_Angeles", "Asia/Tokyo")) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone))
                assertEquals(
                    "the parse must not depend on $zone",
                    expected,
                    KnigavuheScraper.parseRussianDate("Добавлена: 24 августа 2020"),
                )
            }
        } finally {
            java.util.TimeZone.setDefault(original)
        }
    }

    @Test
    fun russianAndRfc822DatesParse() {
        val ms = KnigavuheScraper.parseRussianDate("Добавлена: 24 августа 2020")
        assertNotNull(ms)
        // F8.3/H24: day-precision dates are midnight in Europe/Moscow - the
        // site's zone - never the device's default zone.
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Europe/Moscow"))
        cal.timeInMillis = ms!!
        assertEquals(24, cal.get(java.util.Calendar.DAY_OF_MONTH))
        assertEquals(java.util.Calendar.AUGUST, cal.get(java.util.Calendar.MONTH))
        assertEquals(2020, cal.get(java.util.Calendar.YEAR))
        assertEquals(0, cal.get(java.util.Calendar.HOUR_OF_DAY))
        assertNull(KnigavuheScraper.parseRussianDate("нет даты"))

        val rfc = KnigavuheScraper.parseRfc822Date("Mon, 07 Dec 2026 14:00:03 +0300")
        assertNotNull(rfc)
        assertNull(KnigavuheScraper.parseRfc822Date(null))
    }

    @Test
    fun trackJsonExtractionSurvivesEscapedUrls() {
        // The embedded JSON escapes forward slashes; bracket matching + the
        // serialization json parser must unescape them (fixtures).
        val tracks = scraper.parseTracks(fixture("book_most_trolley.html"))
        assertEquals(3, tracks.size)
        assertTrue(tracks.all { it.url.startsWith("https://") && it.url.contains(".mp3") })
        // player_data.readers carries the narrator for every recorded track.
        assertTrue(tracks.all { !it.playerReaders.isNullOrBlank() })
    }

    @Test
    fun nullJsonValuesInTracksNeverThrowAndOneBrokenTrackSurvives() {
        // Review remediation M9: every field reads through contentOrNull and
        // each element decodes on its own - a JSON null or a broken entry
        // must neither crash the parse nor discard the other tracks.
        val html = (
            "<html><script>new BookPlayer(5, [\n" +
            "{\"id\":1,\"title\":null,\"url\":\"https://s3.knigavuhe.org/1/audio/5/abc123/a.mp3\",\"error\":0,\"duration_float\":null,\"player_data\":null},\n" +
            "{\"id\":\"not-a-number\",\"title\":\"ok\",\"url\":\"https://s3.knigavuhe.org/1/audio/5/abc123/b.mp3\"},\n" +
            "{\"id\":3,\"title\":\"gone\",\"url\":null},\n" +
            "null,\n" +
            "{\"id\":4,\"title\":\"last\",\"url\":\"https://s3.knigavuhe.org/1/audio/5/abc123/d.mp3\",\"error\":0}\n" +
            "]);</script></html>"
        )
        val tracks = scraper.parseTracks(html)
        // The literal `null` element is skipped; every valid JSON object maps
        // (a null FIELD never throws, a broken id falls back to -1).
        assertEquals(4, tracks.size)
        assertEquals("", tracks[0].title) // a null title reads as blank, never a crash
        assertNull(tracks[0].durationSec) // null duration stays null
        assertEquals(-1L, tracks[1].id) // unparseable id falls back, never throws
        assertEquals("", tracks[2].url) // a null url reads as blank, never a crash
        assertEquals("last", tracks[3].title)
    }

    @Test
    fun playableTracksFilterErrorsAndNonCdnUrls() {
        // M9: the playable predicate skips error != 0 and non-CDN URLs; the
        // playable verdict and the chapter list build on it.
        val html = (
            "<html><script>new BookPlayer(6, [\n" +
            "{\"id\":1,\"title\":\"good\",\"url\":\"https://s3.knigavuhe.org/1/audio/6/abc123/x-1.mp3\",\"error\":0},\n" +
            "{\"id\":2,\"title\":\"errored\",\"url\":\"https://s3.knigavuhe.org/1/audio/6/abc123/x-2.mp3\",\"error\":7},\n" +
            "{\"id\":3,\"title\":\"outside\",\"url\":\"https://audio.example.org/trial.mp3\",\"error\":0}\n" +
            "]);</script></html>"
        )
        val page = scraper.parseBookPage(html, "https://knigavuhe.org/book/x/")
        assertTrue(page.playable)
        assertEquals(1, KnigavuheScraper.playableTracks(page.tracks).size)
        assertEquals("good", KnigavuheScraper.playableTracks(page.tracks).single().title)
    }
}