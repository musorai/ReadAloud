// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.LanguageTags

/**
 * Task 10.7: the ABS reuse surface (personalized shelves, series list,
 * filterdata, items-in-progress, entity-grouped search) parsed against
 * RECORDED LIVE FIXTURES from app/src/test/fixtures/abs/ (ABS v2.38.0,
 * 2026-12-06). Group shapes that the small test library never populates
 * (narrators/tags/genres/series) are encoded from the server source
 * (libraryItemsBookFilters.js) so the client models match reality.
 */
class AbsReuseSurfaceTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun fixture(name: String): String =
        File("src/test/fixtures/abs/$name").readText()

    @Test
    fun searchEnvelopeParsesAllEntityGroupsFromRecordedFixture() {
        val response = json.decodeFromString<AbsSearchResponse>(fixture("search_entity_groups.json"))
        assertEquals(1, response.book.size)
        assertEquals("TestBook", response.book[0].libraryItem.media?.metadata?.title)
        assertEquals("TestAuthor", response.authors.single().name)
        assertTrue(response.authors.single().numBooks >= 1)
    }

    @Test
    fun searchEnvelopeParsesSourceVerifiedGroupShapes() {
        // Shapes read from libraryItemsBookFilters.js (ABS v2.38.0):
        // narrators {name, numBooks}; tags/genres {name, numItems};
        // series {series: {...}, books: [libraryItems]}.
        val payload = """
            {"book":[],
             "narrators":[{"name":"Jane Doe","numBooks":3}],
             "tags":[{"name":"fiction","numItems":2}],
             "genres":[{"name":"Fantasy","numItems":5}],
             "series":[{"series":{"id":"s1","name":"Test Series"},"books":[{"id":"b1"}]}],
             "authors":[]}
        """.trimIndent()
        val response = json.decodeFromString<AbsSearchResponse>(payload)
        assertEquals("Jane Doe", response.narrators[0].name)
        assertEquals(3, response.narrators[0].numBooks)
        assertEquals("fiction", response.tags[0].name)
        assertEquals(2, response.tags[0].numItems)
        assertEquals("Fantasy", response.genres[0].name)
        assertEquals(5, response.genres[0].numItems)
        assertEquals("Test Series", response.series[0].series.name)
        assertEquals("b1", response.series[0].books[0].id)
    }

    @Test
    fun personalizedShelvesParseFromRecordedFixture() {
        val shelves = json.decodeFromString<List<AbsShelf>>(fixture("personalized_shelves.json"))
        val ids = shelves.map { it.id }
        assertTrue("recently-added" in ids)
        assertTrue("discover" in ids)
        assertTrue("newest-authors" in ids)
        val newestAuthors = shelves.first { it.id == "newest-authors" }
        assertEquals("authors", newestAuthors.type)
        // entities stay raw JSON; author-type shelves carry author objects.
        val author = newestAuthors.entities[0].jsonObject
        assertEquals("TestAuthor", author["name"]?.jsonPrimitive?.content)
    }

    @Test
    fun filterDataParsesCountsAndLanguages() {
        val data = json.decodeFromString<AbsFilterData>(fixture("filterdata.json"))
        // The test library carries no language data; the key must still parse.
        assertTrue(data.languages.isEmpty())
        assertTrue(data.bookCount >= 1)
    }

    @Test
    fun itemsInProgressParsesRecordedEnvelope() {
        val response = json.decodeFromString<AbsItemsInProgress>(fixture("items_in_progress.json"))
        assertTrue(response.libraryItems.isEmpty())
    }

    @Test
    fun seriesListParsesRecordedEnvelope() {
        val response = json.decodeFromString<AbsSeriesListResponse>(fixture("series_list.json"))
        assertTrue(response.results.isEmpty())
        assertTrue(response.total >= 0)
    }

    @Test
    fun metadataCarriesSeriesLanguageNarrators() {
        val meta = json.decodeFromString<AbsMetadata>(
            """
            {"title":"X","language":"eng","narrators":["Jane Doe"],
             "series":[{"id":"s","name":"S1","sequence":"2.5"}],"publishedYear":"1998"}
            """.trimIndent(),
        )
        assertEquals("eng", meta.language)
        assertEquals(listOf("Jane Doe"), meta.narrators)
        // sequence stays verbatim: fractional positions are valid.
        assertEquals("2.5", meta.series?.single()?.sequence)
    }

    @Test
    fun languageNormalisationHandlesAbsCode() {
        val tag = LanguageTags.normalize("eng")
        assertEquals("en", tag?.tag)
        // The native value round-trips to the server for filter queries.
        assertEquals("eng", tag?.native)
    }
}