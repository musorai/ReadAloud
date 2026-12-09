package org.readaloud.app.data.repository

import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.remote.yandex.YandexGraphQlClient
import org.readaloud.app.data.remote.yandex.YandexHttpClient
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SearchQuery

/**
 * Yandex provider design 5-6, plan Y1.6/Y1.10 + review findings R2/R3/R6/R8:
 * the repository's honesty rules against the Y0 LIVE FIXTURES (served through
 * MockWebServer) with in-memory fake DAOs.
 *
 * - search maps snippets to books (mixed typenames filtered) and truncates
 *   page 0 to pageSize-1 so the federation's fullPage heuristic never
 *   fabricates a second page (R8); page > 0 is empty without network;
 * - results cache per query;
 * - the four entitlement shapes map to the exact tier contract (R2):
 *   available = fully playable; partial-available = capped durationMs with
 *   fullDurationMs, stream-only; unavailable/URL-less = locked rows;
 * - chapter ids are namespaced "{bookId}-t{trackUuid}" and audio URLs carry
 *   the .m3u8 -> .m4a transform (R6);
 * - book fields map from metadata (title/author/narrator/duration/share link/
 *   topics/series/publication date);
 * - malformed payloads raise the unavailable exception (design 13);
 * - getNewReleases is the honest empty page (design section 8, Y0 item 4).
 */
class YandexBookRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: YandexBookRepository
    private lateinit var graphqlClient: YandexGraphQlClient
    private val requestedPaths = mutableListOf<String>()
    private val fakeBooks = FakeBookDao()
    private val fakeChapters = FakeChapterDao()
    private val fakeCache = FakeSearchCacheDao()

    private class FakeBookDao : BookDao {
        val books = mutableMapOf<String, BookEntity>()
        override suspend fun upsert(book: BookEntity) {
            books["${book.source}:${book.id}"] = book
        }
        override suspend fun getById(bookId: String, source: String): BookEntity? =
            books["$source:$bookId"]
        override fun observeBookmarks(): Flow<List<BookEntity>> = flowOf(emptyList())
        override suspend fun setBookmarked(bookId: String, source: String, bookmarked: Boolean) {}
        override suspend fun touchLastPlayed(bookId: String, source: String, timestamp: Long) {}
        override suspend fun setPinned(bookId: String, source: String, pinned: Boolean) {}
        override suspend fun delete(bookId: String, source: String) {}
        override fun observeBookmarkCount(): Flow<Int> = flowOf(0)
    }

    private class FakeChapterDao : ChapterDao {
        val chapters = mutableListOf<ChapterEntity>()
        override suspend fun upsertAll(chapters: List<ChapterEntity>) {
            this.chapters.removeAll { c -> chapters.any { it.id == c.id && it.bookSource == c.bookSource } }
            this.chapters.addAll(chapters)
        }
        override fun observeChapters(bookId: String, source: String): Flow<List<ChapterEntity>> =
            flowOf(chapters.filter { it.bookId == bookId && it.bookSource == source })
        override suspend fun getChapters(bookId: String, source: String): List<ChapterEntity> =
            chapters.filter { it.bookId == bookId && it.bookSource == source }
        override suspend fun getChapter(chapterId: String): ChapterEntity? =
            chapters.firstOrNull { it.id == chapterId }
        override suspend fun updateDownloadStatus(chapterId: String, downloaded: Boolean, localPath: String?, timestamp: Long) {}
        override suspend fun updateAudioUrl(chapterId: String, audioUrl: String, resolvedAt: Long) {}
        override suspend fun countDownloaded(bookId: String, source: String): Int = 0
        override suspend fun deleteForBook(bookId: String, source: String) {}
        override fun observeAllDownloaded(): Flow<List<ChapterEntity>> = flowOf(emptyList())
        override fun observeAllChapters(): Flow<List<ChapterEntity>> = flowOf(chapters)
        override fun observeBooksWithDownloads(): Flow<List<BookEntity>> = flowOf(emptyList())
    }

    private class FakeSearchCacheDao : SearchCacheDao {
        val cache = mutableMapOf<String, SearchCacheEntity>()
        override suspend fun getFresh(key: String, minCachedAt: Long): SearchCacheEntity? =
            cache[key]?.takeIf { it.cachedAt >= minCachedAt }
        override suspend fun getAny(key: String): SearchCacheEntity? = cache[key]
        override suspend fun upsert(entry: SearchCacheEntity) {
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
        val base = server.url("/").toString().trimEnd('/')
        val json = Json { ignoreUnknownKeys = true }
        val httpClient = YandexHttpClient()
        graphqlClient = YandexGraphQlClient(base, httpClient, json)
        val authManager = org.readaloud.app.data.remote.yandex.YandexAuthManager(
            org.readaloud.app.data.local.prefs.SecureSecretStore(
                org.readaloud.app.testing.InMemoryPreferencesDataStore(),
                org.readaloud.app.data.local.prefs.JvmSecretCipher(),
            ),
        )
        repository = YandexBookRepository(base, httpClient, graphqlClient, authManager, fakeBooks, fakeChapters, fakeCache, json)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                val path = request.path.orEmpty()
                // The GraphQL route is the server root (POST); the REST routes
                // are /audiobooks/{id} and /audiobooks/{id}/playlists.json.
                if (request.method == "POST") {
                    return MockResponse().setBody(fixture("search_response.json"))
                }
                return when {
                    path.contains("playlists.json") ->
                        MockResponse().setBody(playlistFixtureFor(path))
                    else -> MockResponse().setBody(metadataFixtureFor(path))
                }
            }
        }
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun fixture(name: String) = File("src/test/fixtures/yandex/$name").readText()

    private fun metadataFixtureFor(path: String): String = when {
        path.contains("VTVT8GzC") -> fixture("meta_vtvt8gzc.json")
        path.contains("ifc2HPy6") -> fixture("meta_ifc2hpy6.json")
        path.contains("bo20PxBv") -> fixture("meta_bo20pxbv.json")
        path.contains("zbmJIHiX") -> fixture("meta_zbmjihix.json")
        path.contains("NWh6hWGI") -> fixture("meta_nwh6hwgi.json")
        else -> """{"audiobook":null}"""
    }

    private fun playlistFixtureFor(path: String): String = when {
        path.contains("VTVT8GzC") -> fixture("playlist_vtvt8gzc.json")
        path.contains("ifc2HPy6") -> fixture("playlist_ifc2hpy6.json")
        path.contains("bo20PxBv") -> fixture("playlist_bo20pxbv.json")
        path.contains("zbmJIHiX") -> fixture("playlist_zbmjihix.json")
        path.contains("NWh6hWGI") -> fixture("playlist_nwh6hwgi.json")
        else -> """{"book":null,"tracks":[]}"""
    }

    private fun searchQuery(text: String, page: Int = 0) =
        SearchQuery(query = text, source = BookSource.YANDEX_BOOKS, page = page)

    // --- Search (plan R8, Y1.6) ---

    @Test
    fun `search maps audiobook snippets and filters other types`() = runBlocking {
        val books = repository.search(searchQuery("Мастер и Маргарита"))
        assertTrue(books.isNotEmpty())
        val first = books.first()
        assertEquals("VTVT8GzC", first.id)
        assertEquals("Мастер и Маргарита", first.title)
        assertEquals(BookSource.YANDEX_BOOKS, first.source)
        assertEquals("Михаил Булгаков", first.author)
        assertTrue(first.narrator.orEmpty().isNotEmpty())
        assertEquals("ru", first.language)
        assertEquals("https://books.yandex.ru/audiobooks/VTVT8GzC", first.url)
        // Snippets carry no duration: null, never invented (plan Y1.6).
        assertNull(first.durationMs)
    }

    @Test
    fun `search truncates page 0 to pageSize-1 so no second page is advertised`() = runBlocking {
        // A full page (20+ audiobook snippets) must come back SHORT so the
        // federation's fullPage heuristic (size >= pageSize) stays false (R8).
        val snippet = """{"__typename":"AudioBook","book":{"uuid":"%UUID%","name":"Книга %N%","authors":[{"name":"Автор"}],"cover":{"url":"https://api.bookmate.ru/x.jpeg"},"topics":[{"title":"Фантастика"}]}}"""
        val page = (1..25).joinToString(",", prefix = "[", postfix = "]") {
            snippet.replace("%UUID%", "UUID$it").replace("%N%", it.toString())
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                return MockResponse().setBody("""{"data":{"search":{"cursor":"","page":$page}}}""")
            }
        }
        val books = repository.search(SearchQuery(query = "фантастика", source = BookSource.YANDEX_BOOKS, pageSize = 20))
        assertEquals(19, books.size)
    }

    @Test
    fun `search page above zero returns empty without any request`() = runBlocking {
        val books = repository.search(searchQuery("anything", page = 1))
        assertTrue(books.isEmpty())
        assertTrue(requestedPaths.isEmpty())
    }

    @Test
    fun `search results cache per query`() = runBlocking {
        repository.search(searchQuery("Мастер и Маргарита"))
        val afterFirst = requestedPaths.size
        repository.search(searchQuery("Мастер и Маргарита"))
        assertEquals(afterFirst, requestedPaths.size)
    }

    // --- Details: the four entitlement shapes (plan R2/R3, Y1.6) ---

    @Test
    fun `fully-free shape - every track playable without caps`() = runBlocking {
        // Captured 2026-12-08: the whole audioplay is anonymously playable.
        // (The SAME book served only its first track on 2026-12-07 - the free
        // window ROTATES; the tier is therefore computed per detail load by
        // design, never persisted as truth.)
        val details = repository.getBookDetails("VTVT8GzC", BookSource.YANDEX_BOOKS)
        assertEquals(39, details.chapters.size)
        assertTrue(details.chapters.all { !it.locked })
        assertTrue(details.chapters.all { it.audioUrl.startsWith("https://audio.bookmate.ru/") })
        assertTrue(details.chapters.all { it.fullDurationMs == null })
        val first = details.chapters.first()
        assertEquals("VTVT8GzC-tAjuktZ1Pb5Hf", first.id)
        assertEquals(1915L * 1000, first.durationMs)
        // This book's playlist carries the offline block: .m3u8 -> .m4a
        // progressive transform (plan R6).
        assertTrue(first.audioUrl.endsWith(".m4a"))
        assertFalse(first.audioUrl.contains(".m3u8"))
    }

    @Test
    fun `locked-rest shape - partial first chapter, the rest locked boundary rows`() = runBlocking {
        // Captured 2026-12-09: NWh6hWGI carries a 300s window of track 1
        // (1173s) and locked tracks 2-36 - the shape Мастер и Маргарита
        // exhibited on 2026-12-07.
        val details = repository.getBookDetails("NWh6hWGI", BookSource.YANDEX_BOOKS)
        assertEquals(36, details.chapters.size)
        val first = details.chapters.first()
        assertFalse(first.locked)
        assertEquals(300L * 1000, first.durationMs)
        assertEquals(1173L * 1000, first.fullDurationMs)
        // This playlist has NO offline block: the master HLS playlist is the
        // audio URL (played via media3-exoplayer-hls; downloads resolve the
        // variant .m4a at enqueue - plan R9 addenda).
        assertTrue(first.audioUrl.endsWith(".m3u8"))
        val locked = details.chapters.last()
        assertTrue(locked.locked)
        assertEquals("", locked.audioUrl)
        // Locked rows keep the full track length so the boundary UI shows the
        // real chapter duration (plan R2).
        assertTrue(locked.durationMs ?: 0L > 0)
    }

    @Test
    fun `multi-track-window shape - partial chapter capped with full duration kept`() = runBlocking {
        val details = repository.getBookDetails("ifc2HPy6", BookSource.YANDEX_BOOKS)
        val partial = details.chapters[2] // track 3: 2600s preview of 2939s
        assertFalse(partial.locked)
        assertEquals(2600L * 1000, partial.durationMs)
        assertEquals(2939L * 1000, partial.fullDurationMs)
        // No offline block in this playlist: HLS master URL.
        assertTrue(partial.audioUrl.endsWith(".m3u8"))
        // Tracks 1-2 fully playable.
        assertNull(details.chapters[0].fullDurationMs)
        assertFalse(details.chapters[0].locked)
    }

    @Test
    fun `single-partial shape - one capped stream-only chapter`() = runBlocking {
        val details = repository.getBookDetails("bo20PxBv", BookSource.YANDEX_BOOKS)
        assertEquals(1, details.chapters.size)
        val only = details.chapters.single()
        assertFalse(only.locked)
        assertEquals(340L * 1000, only.durationMs)
        assertEquals(3323L * 1000, only.fullDurationMs)
    }

    @Test
    fun `fully-free shape - zbmJIHiX anthology all tracks playable`() = runBlocking {
        val details = repository.getBookDetails("zbmJIHiX", BookSource.YANDEX_BOOKS)
        assertEquals(31, details.chapters.size)
        assertTrue(details.chapters.all { !it.locked })
        // The zbmJIHiX playlist carries the offline block: progressive .m4a.
        assertTrue(details.chapters.all { it.audioUrl.startsWith("https://audio.bookmate.ru/") })
        assertTrue(details.chapters.first().audioUrl.endsWith(".m4a"))
    }

    @Test
    fun `details persist book and all chapter rows including locked boundary rows`() = runBlocking {
        repository.getBookDetails("VTVT8GzC", BookSource.YANDEX_BOOKS)
        val cached = repository.getCachedDetails("VTVT8GzC", BookSource.YANDEX_BOOKS)
        assertTrue(cached != null)
        assertEquals(39, cached!!.chapters.size)
        assertTrue(cached.book.durationMs == 64914L * 1000)
        assertTrue(fakeBooks.books.containsKey("YANDEX_BOOKS:VTVT8GzC"))
    }

    // --- Honesty ladders (design 13, plan Y1.9) ---

    @Test
    fun `malformed playlist raises the unavailable exception`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                return MockResponse().setBody("<html>challenge</html>")
            }
        }
        try {
            repository.getBookDetails("VTVT8GzC", BookSource.YANDEX_BOOKS)
            fail("expected YandexBooksUnavailableException")
        } catch (expected: YandexBookRepository.YandexBooksUnavailableException) {
            assertTrue(expected.message.orEmpty().contains("Yandex"))
        }
    }

    @Test
    fun `new releases are the honest empty page (showcase queries unresolved)`() = runBlocking {
        val releases = repository.getNewReleases(BookSource.YANDEX_BOOKS, page = 0)
        assertTrue(releases.isEmpty())
        assertTrue(requestedPaths.isEmpty())
    }
}
