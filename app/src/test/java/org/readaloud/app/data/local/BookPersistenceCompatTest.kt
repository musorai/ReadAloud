// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.NarrationType

/**
 * Phase 10 persistence compatibility (DESIGN.md "Domain model extensions" /
 * "Database migration 2 to 3"):
 *  - pre-extension cached search JSON (no new fields) still parses, with the new
 *    fields defaulted;
 *  - the full field set survives a Book -> BookEntity -> Book round trip, so
 *    bookmarked and offline books persist language, genres, and the date kinds.
 */
class BookPersistenceCompatTest {

    // Mirrors the app's shared Json config (NetworkModule.provideJson).
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    @Test
    fun preExtensionCachedJsonParsesWithDefaults() {
        val legacy = """{"id":"b1","source":"LIBRIVOX","title":"Old Book","author":"Author A","genre":"Drama"}"""
        val book = json.decodeFromString<Book>(legacy)
        assertEquals("Old Book", book.title)
        assertEquals(BookSource.LIBRIVOX, book.source)
        // New fields default.
        assertNull(book.language)
        assertNull(book.languageNative)
        assertNull(book.narrator)
        assertEquals(NarrationType.UNKNOWN, book.narrationType)
        assertTrue(book.genres.isEmpty())
        assertNull(book.seriesName)
        assertNull(book.seriesPosition)
        assertNull(book.publishedYear)
        assertNull(book.releaseDate)
        assertNull(book.addedAt)
        assertNull(book.firstSeenAt)
        assertNull(book.workKey)
    }

    @Test
    fun fullFieldSetRoundTripsThroughJson() {
        val book = sampleBook()
        val encoded = json.encodeToString(book)
        val decoded = json.decodeFromString<Book>(encoded)
        assertEquals(book, decoded)
    }

    @Test
    fun bookEntityRoundTripPreservesDiscoveryFields() {
        val book = sampleBook()
        val entity = book.toEntity()
        val restored = entity.toDomain()
        assertEquals("de", restored.language)
        assertEquals("German", restored.languageNative)
        assertEquals("Markus Wachenheim", restored.narrator)
        assertEquals(NarrationType.HUMAN, restored.narrationType)
        assertEquals(listOf("Drama", "Science Fiction"), restored.genres)
        assertEquals("Drama", restored.genre)
        assertEquals("Sherlock Holmes", restored.seriesName)
        assertEquals("2.5", restored.seriesPosition)
        assertEquals(1887, restored.publishedYear)
        assertEquals(1_600_000_000_000L, restored.releaseDate)
        assertEquals(1_500_000_000_000L, restored.addedAt)
        assertEquals(1_700_000_000_000L, restored.firstSeenAt)
        assertEquals("/works/OL1W", restored.workKey)
    }

    @Test
    fun genrePrimaryFallsBackToFirstOfList() {
        // A source that populates genres but not the single genre field keeps them
        // consistent through the entity round trip.
        val book = sampleBook().copy(genre = null)
        val restored = book.toEntity().toDomain()
        assertEquals("Drama", restored.genre)
        assertEquals(listOf("Drama", "Science Fiction"), restored.genres)
    }

    private fun sampleBook() = Book(
        id = "b1",
        source = BookSource.LIBRIVOX,
        title = "Die Verwandlung",
        author = "Franz Kafka",
        genre = "Drama",
        description = "desc",
        coverUrl = "https://example.test/cover.jpg",
        durationMs = 7_682_000,
        url = "https://librivox.org/x",
        language = "de",
        languageNative = "German",
        narrator = "Markus Wachenheim",
        narrationType = NarrationType.HUMAN,
        genres = listOf("Drama", "Science Fiction"),
        seriesName = "Sherlock Holmes",
        seriesPosition = "2.5",
        publishedYear = 1887,
        releaseDate = 1_600_000_000_000L,
        addedAt = 1_500_000_000_000L,
        firstSeenAt = 1_700_000_000_000L,
        workKey = "/works/OL1W",
    )
}