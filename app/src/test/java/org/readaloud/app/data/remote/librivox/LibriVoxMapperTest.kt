// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librivox

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Mapper tests against RECORDED LIVE FIXTURES (app/src/test/fixtures/librivox/).
 * These fixtures are the contract: if the API shape changes, re-record them and
 * watch this test fail. Never point these tests at the live site.
 */
class LibriVoxMapperTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private fun fixture(name: String) = json.decodeFromString<org.readaloud.app.data.remote.librivox.dto.LibriVoxFeed>(
        File("src/test/fixtures/librivox/$name").readText()
    )

    @Test
    fun `prefix search fixture parses and maps books`() {
        val feed = fixture("search_prefix_count.json")
        assertEquals(3, feed.books.size)

        val book = feed.books.first().toBook()
        assertEquals("47", book.id)
        assertEquals("Count of Monte Cristo", book.title)
        assertEquals("Alexandre Dumas", book.author)
        assertNotNull(book.coverUrl)
        assertTrue(book.coverUrl!!.startsWith("https://"))
        assertNotNull(book.genre)
        assertEquals(org.readaloud.app.domain.model.BookSource.LIBRIVOX, book.source)
    }

    @Test
    fun `duration maps from totaltimesecs seconds to millis`() {
        val feed = fixture("search_prefix_count.json")
        val dto = feed.books.first()
        val book = dto.toBook()
        if (dto.totaltimesecs != null && dto.totaltimesecs > 0) {
            assertEquals(dto.totaltimesecs * 1000, book.durationMs)
        }
    }

    @Test
    fun `chapters map with positions reindexed and durations parsed`() {
        val feed = fixture("single_book.json")
        val details = feed.books.first().toBookDetails()
        assertEquals("47", details.book.id)
        assertEquals(128, details.chapters.size)

        val first = details.chapters.first()
        assertEquals(1, first.position)
        assertEquals("Marseilles–The Arrival", first.title.trim())
        assertTrue(first.audioUrl.startsWith("https://www.archive.org/download/"))
        assertEquals(1_179_000L, first.durationMs) // playtime "1179" seconds

        // positions are contiguous 1..N
        assertEquals((1..details.chapters.size).toList(), details.chapters.map { it.position })
    }

    @Test
    fun `in-progress book with placeholder sections maps to zero chapters`() {
        // newest_desc.json first book is project 23115: 30 sections, all null listen_url
        val feed = fixture("newest_desc.json")
        val inProgress = feed.books.first { it.id == "23115" }
        assertEquals(30, inProgress.sections.size)
        assertEquals(0, inProgress.toChapters().size)
        assertEquals(0, inProgress.toBookDetails().chapters.size)
    }

    @Test
    fun `empty result error body parses`() {
        val feed = fixture("empty_result_404.json")
        assertTrue(feed.books.isEmpty())
        assertNotNull(feed.error)
    }

    @Test
    fun `author search fixture maps multiple authors`() {
        val feed = fixture("search_author_dumas.json")
        assertTrue(feed.books.isNotEmpty())
        feed.books.forEach { dto ->
            val book = dto.toBook()
            assertTrue(book.author.isNotBlank())
            assertTrue(book.author != "Unknown" || dto.authors.isEmpty())
        }
    }

    @Test
    fun `german book maps language, narrator, genres and publication year`() {
        // Recorded live 2026-12-06 (Die Verwandlung, id 2689). LibriVox returns the
        // language as an English display name; the mapper normalises it to a tag and
        // retains the native value for provenance and filtering.
        val feed = fixture("single_book_german.json")
        val book = feed.books.first().toBook()
        assertEquals("2689", book.id)
        assertEquals("de", book.language)
        assertEquals("German", book.languageNative)
        assertEquals("Markus Wachenheim", book.narrator)
        assertEquals(listOf("General Fiction"), book.genres)
        assertEquals(1915, book.publishedYear)
    }

    @Test
    fun `english book maps language and publication year`() {
        val feed = fixture("search_prefix_count.json")
        val book = feed.books.first().toBook()
        assertEquals("en", book.language)
        assertEquals("English", book.languageNative)
        assertEquals(1844, book.publishedYear)
        assertTrue(book.genres.isNotEmpty())
        // Narrators come from the per-section readers array.
        assertNotNull(book.narrator)
    }

    @Test
    fun `unknown language normalises to null and is not guessed`() {
        // A non-language string must not become a tag; the field stays null.
        val feed = fixture("single_book_german.json")
        val dto = feed.books.first().copy(language = "Klingon")
        val book = dto.toBook()
        assertNull(book.language)
        assertNull(book.languageNative)
    }
}