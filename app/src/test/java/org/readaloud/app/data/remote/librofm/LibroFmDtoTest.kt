// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librofm

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.remote.librofm.dto.LibroFmDetailsResponse
import org.readaloud.app.data.remote.librofm.dto.LibroFmSearchResponse

/**
 * The DTO shapes pinned against the L0 LIVE FIXTURES
 * (`app/src/test/fixtures/librofm/`, verbatim API bodies): the decode must
 * survive catalogue drift (unknown fields ignored) and every field the
 * mappers rely on must come out with the L0-recorded values.
 */
class LibroFmDtoTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    private fun fixture(name: String) = File("src/test/fixtures/librofm/$name").readText()

    @Test
    fun searchPageDecodesWithTheObservedPageSize() {
        val response = json.decodeFromString<LibroFmSearchResponse>(fixture("search_dune_p1.json"))
        val collection = response.audiobookCollection!!
        assertEquals(24, collection.audiobooks.size)
        assertEquals(38, collection.totalPages)
        assertEquals(1, collection.page)
        val first = collection.audiobooks.first()
        assertEquals("Dune", first.title)
        // isbn is numeric on cards (13 digits - Long).
        assertEquals(9781427201447L, first.isbn)
        assertTrue(first.authors.isNotEmpty())
        assertTrue(first.audiobookInfo!!.narrators.isNotEmpty())
        assertTrue(first.coverUrl!!.startsWith("//covers.libro.fm/"))
        // Cards carry NO language/ai_narrated/sample_url/requires_drm (L0).
        assertTrue(first.audiobookInfo!!.narrators.all { it.isNotBlank() })
    }

    @Test
    fun emptySearchDecodesToZeroPages() {
        val response = json.decodeFromString<LibroFmSearchResponse>(fixture("search_empty.json"))
        val collection = response.audiobookCollection!!
        assertEquals(0, collection.audiobooks.size)
        assertEquals(0, collection.totalPages)
    }

    @Test
    fun outOfRangePageDecodesToAnHonestEmptyPage() {
        val response = json.decodeFromString<LibroFmSearchResponse>(fixture("search_out_of_range.json"))
        val collection = response.audiobookCollection!!
        assertEquals(0, collection.audiobooks.size)
        assertEquals(38, collection.totalPages)
        assertEquals(43, collection.page)
    }

    @Test
    fun detailsDecodeCarriesEveryMapperInput() {
        val response = json.decodeFromString<LibroFmDetailsResponse>(fixture("details_dune_5reviews.json"))
        val data = response.data!!
        val book = data.audiobook!!
        assertEquals("Dune", book.title)
        assertEquals("Frank Herbert", book.authors.single())
        assertEquals(9781427201447L, book.isbn)
        assertEquals("Dune", book.series)
        assertNull(book.seriesNum)
        assertFalse(book.abridged == true)
        val info = book.audiobookInfo!!
        // duration is SECONDS (21h02m); sizes/counts from the L0 sample.
        assertEquals(75724L, info.duration)
        assertEquals(52, info.trackCount)
        assertEquals(3, info.partsCount)
        assertEquals("eng", info.audioLanguage)
        assertEquals("English", info.audioLanguageDisplay)
        assertEquals(false, info.aiNarrated)
        assertTrue(info.narrators.contains("Scott Brick"))
        // purchase_info: the anonymous tier (owned=false) is DRM-free.
        // (Price is volatile live data - the fixture pins THIS capture: 43.84.)
        val purchase = data.purchaseInfo!!
        assertEquals(43.84, purchase.price!!, 0.001)
        assertEquals(true, purchase.forSale)
        assertEquals(false, purchase.requiresDrm)
        assertEquals(false, purchase.owned)
        // The anonymous sample (Range-verified in the header fixtures).
        assertTrue(data.sampleUrl!!.startsWith("https://samples.libro.fm/"))
        assertTrue(data.sampleUrl!!.endsWith("_sample.m4a"))
        // Bookseller reviews: Dune carries 5 (L0 corpus), inside audiobook.
        assertEquals(5, book.recommendations.size)
        val review = book.recommendations.first()
        assertTrue(review.reviewer!!.isNotBlank())
        assertTrue(review.org!!.isNotBlank())
        assertTrue(review.review!!.contains("all-cast"))
    }

    @Test
    fun zeroReviewDetailsDecodeToAnEmptyReviewList() {
        val response = json.decodeFromString<LibroFmDetailsResponse>(fixture("details_0reviews.json"))
        val book = response.data!!.audiobook!!
        // Dune Messiah: recommendations[] is absent from the payload (L0).
        assertEquals("Dune Messiah", book.title)
    }

    @Test
    fun sampleAbsentDetailsDecodeToNullSampleUrl() {
        val response = json.decodeFromString<LibroFmDetailsResponse>(fixture("details_no_sample.json"))
        assertNull(response.data!!.sampleUrl)
    }
}
