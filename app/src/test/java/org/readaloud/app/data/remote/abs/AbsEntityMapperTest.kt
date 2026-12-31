// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityPageKind

/**
 * Phase 12: the search envelope's entity groups map onto provider-scoped
 * refs. Fixtures are recorded live (app/src/test/fixtures/abs/) plus a
 * source-verified payload for the groups the test library never populates.
 */
class AbsEntityMapperTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun recordedFixtureMapsAuthorsWithCounts() {
        val response = json.decodeFromString<AbsSearchResponse>(
            File("src/test/fixtures/abs/search_entity_groups.json").readText(),
        )
        val results = AbsEntityMapper.searchResults(response)
        val author = results.authors.single()
        assertEquals(EntityPageKind.AUTHOR, author.kind)
        assertEquals(BookSource.ABS_SERVER, author.source)
        assertEquals("TestAuthor", author.name)
        assertTrue(author.count >= 1)
        assertTrue(results.narrators.isEmpty())
        assertTrue(results.genres.isEmpty())
        assertTrue(results.series.isEmpty())
    }

    @Test
    fun sourceVerifiedGroupsMapToRefs() {
        val payload = """
            {"book":[],
             "narrators":[{"name":"Jane Doe","numBooks":3}],
             "tags":[{"name":"fiction","numItems":2}],
             "genres":[{"name":"Fantasy","numItems":5}],
             "series":[{"series":{"id":"s1","name":"Test Series"},"books":[{"id":"b1"},{"id":"b2"}]}],
             "authors":[{"id":"a1","name":"Author One","numBooks":7}]}
        """.trimIndent()
        val results = AbsEntityMapper.searchResults(json.decodeFromString<AbsSearchResponse>(payload))
        assertEquals("Jane Doe", results.narrators.single().name)
        // Narrator/genre refs are addressed by name (the provider's own key).
        assertEquals("Jane Doe", results.narrators.single().id)
        assertEquals(3, results.narrators.single().count)
        assertEquals("Fantasy", results.genres.single().name)
        assertEquals(5, results.genres.single().count)
        assertEquals("s1", results.series.single().id)
        // Series count comes from the books the server attached to the hit.
        assertEquals(2, results.series.single().count)
        assertEquals("a1", results.authors.single().id)
        assertEquals(7, results.authors.single().count)
    }

    @Test
    fun blankIdOrNameHitsAreSkipped() {
        val payload = """
            {"book":[],"narrators":[{"name":"","numBooks":1}],
             "genres":[{"name":"  ","numItems":1}],
             "series":[{"series":{"id":"","name":"No Id"},"books":[]}],
             "authors":[{"id":"","name":"No Id","numBooks":0}]}
        """.trimIndent()
        val results = AbsEntityMapper.searchResults(json.decodeFromString<AbsSearchResponse>(payload))
        assertTrue(results.narrators.isEmpty())
        assertTrue(results.genres.isEmpty())
        assertTrue(results.series.isEmpty())
        assertTrue(results.authors.isEmpty())
    }
}