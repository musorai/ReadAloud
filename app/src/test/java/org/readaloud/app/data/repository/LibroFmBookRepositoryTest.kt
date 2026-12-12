package org.readaloud.app.data.repository

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.CachedPageEnvelope
import org.readaloud.app.data.remote.librofm.LibroFmApi
import org.readaloud.app.data.remote.librofm.LibroFmHttpClient
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.testing.FakeBookCache
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao

/**
 * The anonymous surface against the L0 LIVE FIXTURES (served through
 * MockWebServer; LIBROFM plan L1.6): the pagination contract (1-based
 * conversion, page size 24, honest-empty out-of-range, no fabricated
 * continuation on the last page), card/details mapping with the fresh tier
 * carriers, the metadata-only write (chapter rows NEVER persist pre-download),
 * cache reuse, and the unavailability ladder.
 */
class LibroFmBookRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: LibroFmBookRepository
    private val requestedPaths = mutableListOf<String>()
    private val fakeBooks = FakeBookDao()
    private val fakeChapters = FakeChapterDao()
    private val fakeCache = FakeSearchCacheDao()

    /** The search-cache fake: the shared set has none (search caching is per-source). */
    private class FakeSearchCacheDao : org.readaloud.app.data.local.db.dao.SearchCacheDao {
        val cache = mutableMapOf<String, org.readaloud.app.data.local.db.entity.SearchCacheEntity>()
        override suspend fun getFresh(key: String, minCachedAt: Long) =
            cache[key]?.takeIf { it.cachedAt >= minCachedAt }
        override suspend fun getAny(key: String) = cache[key]
        override suspend fun upsert(entry: org.readaloud.app.data.local.db.entity.SearchCacheEntity) {
            cache[entry.key] = entry
        }
        override suspend fun deleteExpired(maxAge: Long) {}
        override suspend fun clear() {}
    }

    @Before
    fun setup() {
        server = MockWebServer()
        requestedPaths.clear()
        server.start()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                // fixtureFor resolves the NAME; fixture() reads the file - the
                // body must be the pinned content, never the name (the L1.6
                // "JsonDecodingException at offset 0" lesson).
                val name = fixtureFor(request.path.orEmpty())
                    ?: return MockResponse().setResponseCode(404)
                return MockResponse().setBody(fixture(name))
            }
        }
        val client = LibroFmHttpClient(OkHttpClient(), setOf("${server.hostName}:${server.port}"))
        val api = LibroFmApi(baseUrl = server.url("/").toString().trimEnd('/'), httpClient = client, json = testJson)
        repository = LibroFmBookRepository(
            api = api,
            json = testJson,
            bookDao = fakeBooks,
            chapterDao = fakeChapters,
            searchCacheDao = fakeCache,
            bookCache = FakeBookCache(fakeBooks, fakeChapters),
        )
    }

    @After
    fun teardown() {
        try {
            server.shutdown()
        } catch (_: java.io.IOException) {
        }
    }

    private val testJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    private fun fixture(name: String) = File("src/test/fixtures/librofm/$name").readText()

    private fun fixtureFor(path: String): String? = when {
        path.contains("explore/search") && path.contains("page=1") && path.contains("dune") -> "search_dune_p1.json"
        path.contains("explore/search") && path.contains("page=2") -> "search_dune_p2.json"
        path.contains("explore/search") && path.contains("page=38") -> "search_dune_last.json"
        path.contains("explore/search") && path.contains("page=43") -> "search_out_of_range.json"
        path.contains("explore/search") && path.contains("zzxqjqpzzz") -> "search_empty.json"
        path.contains("explore/audiobook_details/9781427201447") -> "details_dune_5reviews.json"
        path.contains("explore/audiobook_details/9781427202376") -> "details_0reviews.json"
        path.contains("explore/audiobook_details/9780733655098") -> "details_no_sample.json"
        else -> null
    }

    private fun searchQuery(page: Int, q: String = "dune") =
        SearchQuery(query = q, source = BookSource.LIBRO_FM, page = page)

    // --- pagination contract ---

    @Test
    fun firstPageConvertsZeroBasedToApiPageAndAdvertisesContinuation() = runBlocking {
        val page = repository.search(searchQuery(page = 0))
        // apiPage = 0 + 1 = 1 on the wire.
        assertTrue(requestedPaths.single().contains("page=1"))
        assertEquals(24, page.books.size)
        assertTrue("a full raw page before the last one advertises continuation", page.fullPage)
        assertEquals("the next zero-based app page", "1", page.nextCursor)
        val first = page.books.first()
        assertEquals("9781427201447", first.id)
        assertEquals("Frank Herbert", first.author)
        assertTrue(first.narrator!!.contains("Scott Brick"))
        assertTrue(first.url!!.endsWith("/audiobooks/9781427201447"))
        assertTrue(first.coverUrl!!.startsWith("https://covers.libro.fm/"))
    }

    @Test
    fun secondPageUsesTheConvertedApiPage() = runBlocking {
        repository.search(searchQuery(page = 1))
        assertTrue(requestedPaths.single().contains("page=2"))
    }

    @Test
    fun lastPageHasNoFabricatedContinuation() = runBlocking {
        // dune_last: page 38 of 38, 21 books (not full).
        val page = repository.search(searchQuery(page = 37))
        assertTrue(requestedPaths.single().contains("page=38"))
        assertEquals(21, page.books.size)
        assertFalse(page.fullPage)
        assertNull("apiPage == total_pages: no next page exists", page.nextCursor)
    }

    @Test
    fun outOfRangePageIsTheHonestEmptyPage() = runBlocking {
        val page = repository.search(searchQuery(page = 42)) // apiPage 43 of 38
        assertEquals(0, page.books.size)
        assertFalse(page.fullPage)
        assertNull(page.nextCursor)
    }

    @Test
    fun resultsCacheWithinTtlSoTheSecondCallCostsNoRequest() = runBlocking {
        val first = repository.search(searchQuery(page = 0))
        val second = repository.search(searchQuery(page = 0))
        assertEquals(1, server.requestCount)
        assertFalse(first.fromCache)
        assertTrue(second.fromCache)
        assertEquals(first.books.map { it.id }, second.books.map { it.id })
    }

    @Test
    fun searchFailureThrowsTheLadderException() = runBlocking {
        // The repository has its own server here; replace the dispatcher so
        // every search answer is a 500 (retries exhaust inside the client).
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500).setBody("boom")
        }
        try {
            repository.search(searchQuery(page = 0))
            fail("expected LibroFmUnavailableException")
        } catch (_: LibroFmBookRepository.LibroFmUnavailableException) {
        }
    }

    // --- details mapping (fresh tier carriers) ---

    @Test
    fun detailsMapTheAnonymousTierWithoutPersistingChapters() = runBlocking {
        val details = repository.getBookDetails("9781427201447", BookSource.LIBRO_FM)
        val book = details.book
        assertEquals("9781427201447", book.id)
        assertEquals("Dune: Book One in the Dune Chronicles", book.title)
        assertEquals("Frank Herbert", book.author)
        assertTrue(book.narrator!!.contains("Scott Brick"))
        assertEquals(75724000L, book.durationMs) // seconds x1000
        assertEquals("en", book.language) // "eng" normalised
        assertEquals("English", book.languageNative)
        assertEquals("Dune", book.seriesName)
        assertNull(book.seriesPosition)
        assertEquals(NarrationType.HUMAN, book.narrationType) // ai_narrated=false
        assertEquals(listOf("Science Fiction", "Fiction"), book.genres)
        assertTrue(book.releaseDate != null) // ISO-8601 parsed
        assertFalse(book.description!!.contains("<"))
        assertTrue(book.url!!.endsWith("/audiobooks/9781427201447"))

        // The fresh tier (never persisted as truth - recomputed per load).
        assertEquals(false, details.owned)
        assertEquals(true, details.forSale)
        assertEquals(false, details.requiresDrm)
        assertEquals("$43.84", details.priceText)
        assertEquals("Ranked #16 in Science Fiction", details.rankText)
        assertEquals(5, details.reviews.size)
        assertTrue(details.reviews.first().text.contains("all-cast"))
        assertTrue(details.reviews.first().org == "Good Company")
        assertTrue(details.sampleUrl!!.startsWith("https://samples.libro.fm/"))
        assertEquals(52, details.trackCount)

        // The row-existence invariant: NO chapter rows pre-download (design 2.6).
        assertEquals(0, details.chapters.size)
        assertEquals(0, fakeChapters.getChapters("9781427201447", BookSource.LIBRO_FM.name).size)
        // The book row IS cached (cacheMetadataOnly).
        assertTrue(fakeBooks.getById("9781427201447", BookSource.LIBRO_FM.name) != null)
    }

    @Test
    fun zeroReviewsDecodeToAnEmptyList() = runBlocking {
        val details = repository.getBookDetails("9781427202376", BookSource.LIBRO_FM)
        assertEquals(0, details.reviews.size)
        // Subtitles append for display (design 6) - this title has one too.
        assertEquals("Dune Messiah: Book Two in the Dune Chronicles", details.book.title)
    }

    @Test
    fun sampleAbsentDetailsRenderNoSampleRow() = runBlocking {
        val details = repository.getBookDetails("9780733655098", BookSource.LIBRO_FM)
        assertNull(details.sampleUrl)
    }

    @Test
    fun malformedDetailsThrowTheLadderException() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setBody("""{"unexpected": true}""")
        }
        try {
            repository.getBookDetails("9781427201447", BookSource.LIBRO_FM)
            fail("expected LibroFmUnavailableException")
        } catch (_: LibroFmBookRepository.LibroFmUnavailableException) {
        }
        // Nothing was cached from a failed load (a failure is never cached).
        assertNull(fakeBooks.getById("9781427201447", BookSource.LIBRO_FM.name))
    }

    // --- new releases ---

    @Test
    fun newReleasesIsTheHonestEmptyPageUntilThePlaylistIsPinned() = runBlocking {
        val page = repository.getNewReleases(BookSource.LIBRO_FM)
        assertEquals(0, page.books.size)
        assertFalse(page.fullPage)
        assertEquals(0, server.requestCount) // no network call at all
    }

    // --- cached reads ---

    @Test
    fun cachedReadsSurviveAcrossDetailsLoads() = runBlocking {
        repository.getBookDetails("9781427201447", BookSource.LIBRO_FM)
        val cached = repository.getCachedDetails("9781427201447", BookSource.LIBRO_FM)
        // The cached read carries the persisted book; the tier carriers are
        // per-load metadata (design 6) and absent from a cached read.
        assertEquals("Dune: Book One in the Dune Chronicles", cached!!.book.title)
    }
}
