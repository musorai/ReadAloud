// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.testing.AbsMockHarness

/**
 * Register row "AbsSearchResponseTest" (docs/e2e-testing.md, v0.0.13): the
 * `/api/libraries/:id/search` envelope is `{book:[{libraryItem}],...}` with
 * narrators/tags/genres/series/authors groups and NO `results` key. Parsing
 * it as the items envelope returned zero books for every server-source query
 * — the v0.0.13 defect.
 *
 * The envelope here parses from the RECORDED fixture
 * (`search_entity_groups.json`, ABS v2.38.0, recorded live); the client-level
 * "a server-source query returns books" runs the recorded body through the
 * real [AbsClient.search]. The end-to-end half of the row is
 * [org.readaloud.app.ui.SearchAbsE2ETest.serverSourceQueryReturnsBooks]; the
 * entity-group shapes are additionally covered by
 * [org.readaloud.app.data.remote.abs.AbsReuseSurfaceTest].
 */
class AbsSearchResponseTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun searchEnvelopeParsesFromTheRecordedFixture() {
        val body = java.io.File("src/test/fixtures/abs/search_entity_groups.json").readText()
        val parsed = json.decodeFromString(AbsSearchResponse.serializer(), body)
        assertEquals(1, parsed.book.size)
        val item = parsed.book.single().libraryItem
        assertEquals("TestBook", item.media?.metadata?.title)
        assertEquals("TestAuthor", item.media?.metadata?.authorName)
        // The server-source query's books come out of the `book` group — the
        // envelope has no `results` key to mis-read.
        val books = parsed.book.map { it.libraryItem }
        assertTrue(books.isNotEmpty())
        assertEquals("TestBook", books.single().media?.metadata?.title)
    }

    @Test
    fun serverSourceQueryReturnsBooksThroughTheClient() = runTest {
        AbsMockHarness().use { harness ->
            harness.enqueueFixture("search_entity_groups.json")
            val response = harness.client.search("lib1", "TestBook")
            assertEquals("/api/libraries/lib1/search?q=TestBook", harness.takePath())
            assertEquals(1, response.book.size)
            assertEquals("TestBook", response.book.single().libraryItem.media?.metadata?.title)
        }
    }
}
