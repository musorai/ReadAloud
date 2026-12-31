// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.testing.AbsMockHarness

/**
 * Register row "AbsHarnessTest" (docs/e2e-testing.md, foundation): the shared
 * MockWebServer harness ([org.readaloud.app.testing.AbsMockHarness]) drives
 * the REAL client stack against the RECORDED fixtures — personalized shelves,
 * series list, filterdata and the entity-grouped search envelope — proving
 * the harness (and the DTOs it feeds) parse every recorded shape. There is no
 * FakeAbsServer class; recorded fixtures plus this harness are the fake
 * server. The pure-parse halves of these fixtures are additionally covered by
 * [AbsReuseSurfaceTest]; the search envelope has its own register row
 * ([AbsSearchResponseTest]).
 */
class AbsHarnessTest {

    @Test
    fun personalizedShelvesAreServedAndParsedFromTheRecordedFixture() = runTest {
        AbsMockHarness().use { harness ->
            harness.enqueueFixture("personalized_shelves.json")
            val shelves = harness.client.personalizedShelves("lib1")
            assertTrue(harness.takePath().endsWith("/api/libraries/lib1/personalized"))
            val ids = shelves.map { it.id }
            assertTrue("recently-added" in ids)
            assertTrue("discover" in ids)
            assertTrue("newest-authors" in ids)
            assertEquals("authors", shelves.first { it.id == "newest-authors" }.type)
        }
    }

    @Test
    fun seriesListIsServedAndParsedFromTheRecordedFixture() = runTest {
        AbsMockHarness().use { harness ->
            harness.enqueueFixture("series_list.json")
            val series = harness.client.series("lib1")
            assertTrue(harness.takePath().startsWith("/api/libraries/lib1/series?"))
            // The recorded test library carries no series: the envelope parses
            // with its paging fields intact.
            assertTrue(series.results.isEmpty())
            assertEquals(0, series.total)
            assertEquals(5, series.limit)
        }
    }

    @Test
    fun filterDataIsServedAndParsedFromTheRecordedFixture() = runTest {
        AbsMockHarness().use { harness ->
            harness.enqueueFixture("filterdata.json")
            val data = harness.client.filterData("lib1")
            assertTrue(harness.takePath().endsWith("/api/libraries/lib1/filterdata"))
            assertEquals(1, data.bookCount)
            assertEquals(1, data.authorCount)
            assertTrue(data.languages.isEmpty())
        }
    }

    @Test
    fun searchEnvelopeIsServedAndParsedFromTheRecordedFixture() = runTest {
        AbsMockHarness().use { harness ->
            harness.enqueueFixture("search_entity_groups.json")
            val response = harness.client.search("lib1", "TestBook")
            assertTrue(harness.takePath().startsWith("/api/libraries/lib1/search?"))
            assertEquals(1, response.book.size)
            assertEquals("TestBook", response.book.single().libraryItem.media?.metadata?.title)
        }
    }
}
