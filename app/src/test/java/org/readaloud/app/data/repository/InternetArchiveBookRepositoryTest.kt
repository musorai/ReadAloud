// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.remote.internetarchive.InternetArchiveApi
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.OfflineException
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.testing.FakeBookCache
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao
import org.readaloud.app.testing.TestSettingsRepository
import retrofit2.HttpException
import retrofit2.Retrofit
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Internet Archive repository rules against MockWebServer (review remediation
 * F6.8, T1): offline is an ERROR (no cached search pages exist for IA), the
 * Audiobooks merge paginates past page 2 with rows = pageSize always (H29) and
 * fetches pages k AND k+1 when the tagged/rest split needs it, a metadata 404
 * is a not-found, and a blank identifier never reaches the network (M8).
 */
class InternetArchiveBookRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: InternetArchiveBookRepository
    private var online = true
    private val requestCount = intArrayOf(0)
    private val rowsSeen = mutableSetOf<Int>()
    private val rawQueries = mutableListOf<String>()
    private var failTaggedCount = false

    private val monitor = object : org.readaloud.app.data.remote.NetworkMonitor {
        override val isOnline: kotlinx.coroutines.flow.Flow<Boolean> =
            kotlinx.coroutines.flow.flowOf(true)
        override val isOnWifiFlow: kotlinx.coroutines.flow.Flow<Boolean> =
            kotlinx.coroutines.flow.flowOf(true)
        override fun isCurrentlyOnline(): Boolean = online
        override fun isOnWifi(): Boolean = true
    }

    private val metadataStatus = intArrayOf(200)
    private val metadataBody = arrayOf(metaJson("ia-1"))

    private fun metaJson(id: String) =
        """{"metadata":{"identifier":"$id","title":"IA Book","creator":"IA Author",
            "language":"eng"},"files":[]}"""

    private fun doc(id: String) =
        """{"identifier":"$id","title":"Title $id","creator":"Author","language":"eng","year":2020}"""

    @Before
    fun setup() {
        server = MockWebServer()
        requestCount[0] = 0
        online = true
        metadataStatus[0] = 200
        // Audiobooks fixture: TAGGED index [t1, t2, t3] (numFound 3), REST index
        // [r1..r5] (numFound 5). pageSize 2 exercises the k/k+1 window slicing.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestCount[0]++
                val path = request.path.orEmpty()
                if (path.startsWith("/metadata/")) {
                    return MockResponse().setResponseCode(metadataStatus[0])
                        .setHeader("Content-Type", "application/json")
                        .setBody(metadataBody[0])
                }
                val url = request.requestUrl!!
                val q = url.queryParameter("q").orEmpty()
                val rows = url.queryParameter("rows")!!.toInt()
                rowsSeen.add(rows)
                rawQueries.add(request.path.orEmpty())
                val page = url.queryParameter("page")!!.toInt()
                // Review A5: the count probe is gone - the tagged PAGE
                // fetch is what fails now (any rows).
                if (failTaggedCount && q.contains("subject:(audiobooks")) {
                    return MockResponse().setResponseCode(500)
                }
                // The indices as the fixture defines them: slices by
                // (1-based page, rows) so ANY page size reads the same
                // underlying index consistently.
                val tagged = listOf("t1", "t2", "t3")
                val rest = listOf("r1", "r2", "r3", "r4", "r5")
                val body = when {
                    // The tagged-count probe (rows=1): an empty docs array; the
                    // common envelope below carries numFound.
                    rows == 1 && q.contains("subject:(audiobooks") -> docs()

                    // The tagged index pages (1-based).
                    q.contains("subject:(audiobooks") ->
                        tagged.drop((page - 1) * rows).take(rows)
                            .joinToString(",", prefix = "[", postfix = "]") { doc(it) }

                    // The rest index pages (1-based).
                    else ->
                        rest.drop((page - 1) * rows).take(rows)
                            .joinToString(",", prefix = "[", postfix = "]") { doc(it) }
                }
                val numFound = if (q.contains("subject:(audiobooks")) 3 else 5
                return MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """{"response":{"numFound":$numFound,"start":0,"docs":$body}}""",
                    )
            }

            private fun docs(vararg ids: String): String =
                ids.joinToString(",", prefix = "[", postfix = "]") { doc(it) }
        }
        server.start()
        val json = Json { ignoreUnknownKeys = true }
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(InternetArchiveApi::class.java)
        repository = InternetArchiveBookRepository(
            api,
            FakeBookDao(),
            FakeChapterDao(),
            FakeBookCache(FakeBookDao(), FakeChapterDao()),
            monitor,
            TestSettingsRepository(),
            json,
            null, // no Android context
            File("src/main/assets/eligibility-manifest.json").readText(),
        )
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun audiobooks(page: Int) = SearchQuery(
        query = "", source = BookSource.INTERNET_ARCHIVE,
        audioType = IaAudioType.AUDIOBOOKS, page = page, pageSize = 2,
    )

    /** Review: "All audio" WITH a term ranks tagged audiobooks first. */
    private fun allAudioWithTerm(page: Int) = SearchQuery(
        query = "copperfield", source = BookSource.INTERNET_ARCHIVE,
        audioType = IaAudioType.ALL, page = page, pageSize = 3,
    )

    @Test
    fun allAudioWithTermPutsTaggedAudiobooksBeforeRest() = runTest {
        // Review: plain IA relevance put a single-chapter upload, a foreign
        // edition and a news clip above the real LibriVox audiobooks. With a
        // term, ALL reuses the tagged/rest split: tagged items (librivoxaudio
        // collection) come first, the rest (everything else) after.
        val page = repository.search(allAudioWithTerm(0))
        assertEquals(listOf("t1", "t2", "t3"), page.books.map { it.id })
        // The tagged index holds exactly this page's worth: the index ends.
        assertFalse(page.fullPage)
        assertNull(page.nextCursor)
    }

    @Test
    fun allAudioPageSpanningTheTaggedRestBoundaryHasNoDuplicatesOrGaps() = runTest {
        // pageSize 3, tagged index t1..t3, rest r1..r5:
        // page 0 = [t1, t2, t3]; page 1 = [r1, r2, r3] - the boundary is
        // seamless: no item repeats, none is lost.
        val page0 = repository.search(allAudioWithTerm(0))
        val page1 = repository.search(allAudioWithTerm(1))
        val page0Ids = page0.books.map { it.id }
        val page1Ids = page1.books.map { it.id }
        assertEquals(listOf("t1", "t2", "t3"), page0Ids)
        assertEquals(listOf("r1", "r2", "r3"), page1Ids)
        assertEquals("no duplicates across the boundary", 6, (page0Ids + page1Ids).distinct().size)
    }

    @Test
    fun podcastsRankingIsUnchanged() = runTest {
        // PODCASTS keeps its subject-clause query and single-fetch shape:
        // one advancedsearch (rows = pageSize), no tagged/rest machinery.
        repository.search(
            SearchQuery(
                query = "", source = BookSource.INTERNET_ARCHIVE,
                audioType = IaAudioType.PODCASTS, page = 0, pageSize = 2,
            ),
        )
        assertTrue(
            "the podcast clause rides the query",
            rawQueries.single().contains("podcast"),
        )
        assertEquals(setOf(2), rowsSeen)
    }

    @Test
    fun offlineIsAnErrorNeverAnEmptyPage() = runTest {
        online = false
        try {
            repository.search(SearchQuery(query = "kafka", source = BookSource.INTERNET_ARCHIVE))
            throw AssertionError("expected OfflineException")
        } catch (expected: OfflineException) {
        }
        assertEquals(0, requestCount[0])
    }

    @Test
    fun audiobooksMergePaginatesTaggedFirstThenRest() = runTest {
        // Page 0: [t1, t2] (the tagged window alone fills the page).
        val page0 = repository.search(audiobooks(0))
        assertEquals(listOf("t1", "t2"), page0.books.map { it.id })
        assertTrue(page0.fullPage)

        // Page 1: the last tagged item, then the rest index begins.
        val page1 = repository.search(audiobooks(1))
        assertEquals(listOf("t3", "r1"), page1.books.map { it.id })
        assertTrue(page1.fullPage)
    }

    @Test
    fun audiobooksBeyondPageTwoFetchesPagesKAndKPlusOneWithRowsEqualToPageSize() = runTest {
        // Skip to page 3: offset 6 sits inside the rest index at restOffset 3,
        // which spans rest pages k (page 2) and k+1 (page 3).
        val page3 = repository.search(audiobooks(3))
        assertEquals(listOf("r4", "r5"), page3.books.map { it.id })
        assertFalse("the merged index ends here", page3.fullPage)
        assertNull(page3.nextCursor)
        // H29: no fetch asks for rows beyond the page size - and review A5
        // removed the rows=1 count probe entirely.
        assertEquals(setOf(2), rowsSeen)
    }

    @Test
    fun noDuplicatesAcrossTheMergedPages() = runTest {
        val seen = mutableListOf<String>()
        for (p in 0..3) {
            seen += repository.search(audiobooks(p)).books.map { it.id }
        }
        assertEquals(seen.size, seen.distinct().size)
    }

    @Test
    fun aMetadata404IsNotFound() = runTest {
        metadataStatus[0] = 404
        try {
            repository.getBookDetails("missing-item", BookSource.INTERNET_ARCHIVE)
            throw AssertionError("expected the not-found error")
        } catch (expected: InternetArchiveBookNotfoundException) {
        }
    }

    @Test
    fun aBlankIdentifierNeverReachesTheNetwork() = runTest {
        try {
            repository.getBookDetails("  ", BookSource.INTERNET_ARCHIVE)
            throw AssertionError("expected the not-found error")
        } catch (expected: InternetArchiveBookNotfoundException) {
        }
        assertEquals(0, requestCount[0])
    }

    // --- Review round 2: majors 2, items 11, 18 ---

    @Test
    fun searchRequestsThePublicdateFieldForAddedAt() = runTest {
        // Major 2: publicdate drives addedAt (F6.7) and F8.4's updates scan -
        // without it in fl[] advancedsearch never returns the field.
        repository.search(SearchQuery(query = "verne", source = BookSource.INTERNET_ARCHIVE))
        assertTrue("fl[] captured on every call", rawQueries.isNotEmpty())
        for (field in listOf("identifier", "title", "creator", "language", "year", "publicdate")) {
            assertTrue(
                "fl[] carried $field in ${rawQueries.first()}",
                rawQueries.all { it.contains("fl%5B%5D=$field") },
            )
        }
    }

    @Test
    fun aFailedTaggedCountMarksThePagePartial() = runTest {
        // Item 18: the tagged-count probe failing no longer silently drops
        // the page to rest-only - the page reports PARTIAL (honest gap).
        failTaggedCount = true
        val page = repository.search(audiobooks(0))
        assertTrue(page.partial)
        assertFalse(page.fullPage)
        assertNull(page.nextCursor)
        assertTrue(page.books.isNotEmpty()) // the rest index still delivered
    }

    @Test
    fun offlineDetailsWithNoCacheThrowOfflineNeverNotFound() = runTest {
        // Item 11: an offline load with nothing cached is the F5.0 offline
        // error - "not found" is reserved for a definite 404.
        online = false
        try {
            repository.getBookDetails("ia-offline", BookSource.INTERNET_ARCHIVE)
            throw AssertionError("expected OfflineException")
        } catch (expected: OfflineException) {
        }
    }
}
