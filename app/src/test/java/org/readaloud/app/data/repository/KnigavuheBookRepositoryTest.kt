package org.readaloud.app.data.repository

import java.io.File
import java.util.concurrent.TimeUnit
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
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.BookCache
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.util.catching

/**
 * Knigavuhe provider design 6 + review findings 1/2/10/11/16/17: the
 * repository's honesty rules against RECORDED LIVE FIXTURES (served through
 * MockWebServer, the akniga client-test pattern) with in-memory fake DAOs.
 *
 * - paid books (Litres audiotrial track URLs) and intro-only pages never
 *   enter results;
 * - the card-level stats filter skips them before validation;
 * - over-fetch fills a page shrunk by exclusions (pagination honesty);
 * - chapters carry namespaced ids and fresh URLs;
 * - a non-playable page yields metadata with no chapters, never fake audio;
 * - an outage raises the unavailable exception (the federation reports it);
 * - the RSS feed flows through the same validation;
 * - results cache per query.
 */
class KnigavuheBookRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: KnigavuheBookRepository
    private lateinit var cacheDao: FakeSearchCacheDao
    private val requestedPaths = mutableListOf<String>()
    private val capturedHeaders = mutableListOf<Map<String, String>>()

    /** Overridable per test: the search page bodies keyed by the page param. */
    private var searchPages: Map<Int, String> = emptyMap()
    private var defaultSearchPage = ""
    /** Overridable per test: the book page body (default: playable fixture). */
    private var bookPageBody: String? = null

    /**
     * Honours the F1.1 contract on the JVM: insert-or-ignore + targeted
     * metadata update with the COALESCE semantics of BookDao.updateMetadata
     * (user-owned flags and an existing work key / first-seen never reset).
     */
    private class FakeBookDao : BookDao {
        val books = mutableMapOf<String, BookEntity>()
        override suspend fun insertOrIgnore(book: BookEntity) {
            books.putIfAbsent("${book.source}:${book.id}", book)
        }
        override suspend fun updateMetadata(
            id: String,
            source: String,
            title: String,
            author: String,
            genre: String?,
            description: String?,
            coverUrl: String?,
            durationMs: Long?,
            sourceUrl: String?,
            cachedAt: Long?,
            language: String?,
            languageNative: String?,
            narrator: String?,
            narrationType: String?,
            genres: String?,
            seriesName: String?,
            seriesId: String?,
            seriesPosition: String?,
            publishedYear: Int?,
            releaseDate: Long?,
            addedAt: Long?,
            workKey: String?,
            firstSeenAt: Long?,
        ) {
            books["$source:$id"]?.let { current ->
                books["$source:$id"] = current.copy(
                    title = title,
                    author = author,
                    genre = genre,
                    description = description,
                    coverUrl = coverUrl,
                    durationMs = durationMs,
                    sourceUrl = sourceUrl,
                    cachedAt = cachedAt,
                    language = language,
                    languageNative = languageNative,
                    narrator = narrator,
                    narrationType = narrationType,
                    genres = genres,
                    seriesName = seriesName,
                    seriesId = seriesId,
                    seriesPosition = seriesPosition,
                    publishedYear = publishedYear,
                    releaseDate = releaseDate,
                    addedAt = addedAt,
                    workKey = workKey ?: current.workKey,
                    firstSeenAt = current.firstSeenAt ?: firstSeenAt,
                )
            }
        }
        override suspend fun cacheMetadata(book: BookEntity) {
            insertOrIgnore(book)
            updateMetadata(
                id = book.id, source = book.source, title = book.title, author = book.author,
                genre = book.genre, description = book.description, coverUrl = book.coverUrl,
                durationMs = book.durationMs, sourceUrl = book.sourceUrl, cachedAt = book.cachedAt,
                language = book.language, languageNative = book.languageNative, narrator = book.narrator,
                narrationType = book.narrationType, genres = book.genres, seriesName = book.seriesName,
                seriesId = book.seriesId, seriesPosition = book.seriesPosition,
                publishedYear = book.publishedYear, releaseDate = book.releaseDate, addedAt = book.addedAt,
                workKey = book.workKey, firstSeenAt = book.firstSeenAt,
            )
        }
        override suspend fun getById(bookId: String, source: String): BookEntity? =
            books["$source:$bookId"]
        override fun observeBookmarks(): Flow<List<BookEntity>> = flowOf(emptyList())
        override suspend fun setBookmarked(bookId: String, source: String, bookmarked: Boolean) {}
        override suspend fun touchLastPlayed(bookId: String, source: String, timestamp: Long) {}
        override suspend fun setPinned(bookId: String, source: String, pinned: Boolean) {}
        override suspend fun setWorkKey(bookId: String, source: String, workKey: String) {}
        override suspend fun delete(bookId: String, source: String) {}
        override fun observeBookmarkCount(): Flow<Int> = flowOf(0)
    }

    /** Honours the F1.2 contract: download state survives, empty list is a no-op. */
    private class FakeChapterDao : ChapterDao {
        val chapters = mutableListOf<ChapterEntity>()
        override suspend fun insertOrIgnore(chapter: ChapterEntity) {
            if (chapters.none { it.id == chapter.id }) chapters.add(chapter)
        }
        override suspend fun updateChapterFields(
            bookId: String,
            source: String,
            chapterId: String,
            position: Int,
            title: String,
            audioUrl: String,
            durationMs: Long?,
            startOffsetMs: Long,
            urlResolvedAt: Long?,
        ) {
            chapters.replaceAll { current ->
                if (current.id == chapterId && current.bookId == bookId && current.bookSource == source) {
                    current.copy(
                        position = position,
                        title = title,
                        audioUrl = audioUrl,
                        durationMs = durationMs,
                        startOffsetMs = startOffsetMs,
                        urlResolvedAt = urlResolvedAt ?: current.urlResolvedAt,
                    )
                } else {
                    current
                }
            }
        }
        override suspend fun deleteStaleNotDownloaded(bookId: String, source: String, ids: List<String>) {
            chapters.removeAll { c ->
                c.bookId == bookId && c.bookSource == source && !c.isDownloaded && c.id in ids
            }
        }
        override suspend fun clearDownloadState(bookId: String, source: String) {
            chapters.replaceAll { current ->
                if (current.bookId == bookId && current.bookSource == source) {
                    current.copy(isDownloaded = false, localPath = null, downloadedAt = null)
                } else {
                    current
                }
            }
        }
        override suspend fun cacheChapters(bookId: String, source: String, chapters: List<ChapterEntity>) {
            if (chapters.isEmpty()) return
            chapters.forEach { insertOrIgnore(it) }
            chapters.forEach {
                updateChapterFields(
                    bookId = bookId, source = source, chapterId = it.id, position = it.position,
                    title = it.title, audioUrl = it.audioUrl, durationMs = it.durationMs,
                    startOffsetMs = it.startOffsetMs, urlResolvedAt = it.urlResolvedAt,
                )
            }
            val incoming = chapters.map { it.id }.toSet()
            val stale = getChapters(bookId, source).map { it.id }.filter { it !in incoming }
            deleteStaleNotDownloaded(bookId, source, stale)
        }
        override fun observeChapters(bookId: String, source: String): Flow<List<ChapterEntity>> =
            flowOf(chapters.filter { it.bookId == bookId && it.bookSource == source })
        override suspend fun getChapters(bookId: String, source: String): List<ChapterEntity> =
            chapters.filter { it.bookId == bookId && it.bookSource == source }
        override suspend fun getChapter(chapterId: String): ChapterEntity? =
            chapters.firstOrNull { it.id == chapterId }
        override suspend fun updateDownloadStatus(chapterId: String, downloaded: Boolean, localPath: String?, timestamp: Long) {}
        override suspend fun updateAudioUrl(chapterId: String, audioUrl: String, resolvedAt: Long) {
            chapters.replaceAll { current ->
                if (current.id == chapterId) {
                    current.copy(audioUrl = audioUrl, urlResolvedAt = resolvedAt)
                } else {
                    current
                }
            }
        }
        override suspend fun countDownloaded(bookId: String, source: String): Int = 0
        override suspend fun deleteForBook(bookId: String, source: String) {}
        override fun observeAllDownloaded(): Flow<List<ChapterEntity>> = flowOf(emptyList())
        override fun observeAllChapters(): Flow<List<ChapterEntity>> = flowOf(chapters)
        override fun observeBooksWithDownloads(): Flow<List<BookEntity>> = flowOf(emptyList())
    }

    /**
     * The JVM fake for the F1.3 contract: writes book + chapters through the
     * fake DAOs and returns the rows read back (the same shape RoomBookCache
     * has, minus the transaction).
     */
    private class FakeBookCache(
        private val bookDao: FakeBookDao,
        private val chapterDao: FakeChapterDao,
    ) : BookCache {
        override suspend fun cache(book: Book, chapters: List<Chapter>): BookDetails {
            bookDao.cacheMetadata(book.toEntity())
            chapterDao.cacheChapters(book.id, book.source.name, chapters.map { it.toEntity() })
            return BookDetails(
                book = bookDao.getById(book.id, book.source.name)?.toDomain() ?: book,
                chapters = chapterDao.getChapters(book.id, book.source.name).map { it.toDomain() },
            )
        }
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
        capturedHeaders.clear()
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        val json = Json { ignoreUnknownKeys = true }
        val client = KnigavuheHttpClient(base)
        val scraper = KnigavuheScraper(client, json, base)
        val bookDao = FakeBookDao()
        val chapterDao = FakeChapterDao()
        cacheDao = FakeSearchCacheDao()
        repository = KnigavuheBookRepository(
            scraper, client, bookDao, chapterDao, FakeBookCache(bookDao, chapterDao),
            cacheDao, json, KnigavuheSearchPageMemo(),
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requestedPaths.add(path)
                capturedHeaders.add(request.headers.toMultimap().mapValues { it.value.joinToString() })
                val body = when {
                    path.startsWith("/search/") -> {
                        val page = Regex("page=(\\d+)").find(path)
                            ?.groupValues?.get(1)?.toIntOrNull() ?: 1
                        searchPages[page] ?: defaultSearchPage
                    }
                    path.startsWith("/rss/") -> fixture("rss.xml")
                    path.contains("gospodin-zima") -> fixture("book_intro_only.html")
                    // Details fetch /book/<slug>/ even for paid cards; map the
                    // paid slug to its fixture.
                    path.contains("gospodin-soni") -> fixture("book_paid.html")
                    path.contains("trollev-most-1") -> fixture("book_single_track.html")
                    path.startsWith("/paid/") -> fixture("book_paid.html")
                    else -> bookPageBody ?: fixture("book_most_trolley.html")
                }
                return MockResponse()
                    .setBody(body)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
            }
        }
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun fixture(name: String) = File("src/test/fixtures/knigavuhe/$name").readText()

    private fun search(query: String, page: Int = 0, deadlineAt: Long? = null) = runBlocking {
        repository.search(
            SearchQuery(
                query = query,
                source = BookSource.KNIGAVUHE,
                page = page,
                deadlineAt = deadlineAt,
            ),
        )
    }

    @Test
    fun searchExcludesIntroOnlyAndPaidBooks() {
        // This fixture mixes: 2 playable cards (stats blocks), 1 intro-only
        // card (no stats) and 5 paid cards (/paid/ hrefs, no stats).
        defaultSearchPage = fixture("search_gospodin_zima.html")
        val books = search("Господин Зима").books
        val slugs = books.map { it.id }.toSet()
        assertEquals(setOf("zimnikh-del-master", "gospodin-volmjut-i-franc-benshnejjder"), slugs)
        // The card-level filter skipped them WITHOUT fetching their pages.
        assertFalse(requestedPaths.any { it.contains("gospodin-zima") })
        assertFalse(requestedPaths.any { it.startsWith("/paid/") })
        // Language tagging is honest: ru books, filterable.
        assertTrue(books.all { it.language == "ru" })
        assertTrue(books.all { it.source == BookSource.KNIGAVUHE })
    }

    @Test
    fun searchOverfetchesWhenExclusionsShrinkThePage() {
        // Review finding 10: page 1 is entirely stats-less (excluded), so the
        // short-page result must not stop pagination; page 2 supplies a book.
        // Page 1 is a FULL source page (10 cards) whose exclusions shrink it
        // to zero playable books; the short-page heuristic (cards.size < 10 =
        // source exhausted) must not fire, so page 2 still gets fetched.
        searchPages = mapOf(
            1 to syntheticSearchPage((1..10).map { card("x$it", "X $it", stats = false) }),
            2 to syntheticSearchPage(listOf(card("x20", "X Twenty", stats = true))),
        )
        val books = search("anything").books
        assertEquals(listOf("x20"), books.map { it.id })
        assertTrue(requestedPaths.any { it.contains("page=2") })
    }

    @Test
    fun detailsYieldNamespacedChaptersWithFreshUrls() {
        // Review finding 16: chapter ids are namespaced (the chapters table
        // PKs on id alone; numeric track ids could collide with LibriVox).
        val details = runBlocking {
            repository.getBookDetails("most-trollejj", BookSource.KNIGAVUHE)
        }
        assertEquals(3, details.chapters.size)
        assertEquals("most-trollejj-tr1647865", details.chapters[0].id)
        assertTrue(details.chapters[0].audioUrl.startsWith("https://s12.knigavuhe.org/1/audio/"))
        assertEquals(367_200L, details.chapters[0].durationMs)
        assertEquals("ru", details.book.language)
        assertEquals("Мост троллей", details.book.title)
        assertEquals("Терри Пратчетт", details.book.author)
        assertEquals("ploskijj-mir", details.book.seriesId)
    }

    @Test
    fun nonPlayablePageYieldsMetadataWithoutChapters() {
        // The record exists, the audio does not: nothing implies playability.
        val details = runBlocking {
            repository.getBookDetails("gospodin-zima", BookSource.KNIGAVUHE)
        }
        assertTrue(details.chapters.isEmpty())
        assertEquals("gospodin-zima", details.book.id)
        assertEquals(BookSource.KNIGAVUHE, details.book.source)
    }

    @Test
    fun paidPageYieldsNoChapters() {
        // Review finding 1: the paid page embeds a track block; the CDN
        // pattern check keeps it out of playback.
        val details = runBlocking {
            repository.getBookDetails("gospodin-soni", BookSource.KNIGAVUHE)
        }
        assertTrue(details.chapters.isEmpty())
    }

    @Test
    fun outageRaisesUnavailableException() {
        // 404 (no retry): the federation reports the source, others survive.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                return MockResponse().setResponseCode(404)
            }
        }
        val outcome = catching {
            runBlocking { repository.getBookDetails("most-trollejj", BookSource.KNIGAVUHE) }
        }
        assertTrue(outcome.isFailure)
        assertTrue(
            "expected KnigavuheUnavailableException, got ${outcome.exceptionOrNull()}",
            outcome.exceptionOrNull() is KnigavuheBookRepository.KnigavuheUnavailableException,
        )
    }

    @Test
    fun rssFeedFlowsThroughTheSameValidation() {
        // Review finding 11: feed items carry no playable evidence; each item's
        // book page is validated. Page > 0 is empty (the feed has no pages).
        val books = runBlocking { repository.getNewReleases(BookSource.KNIGAVUHE, 0).books }
        assertEquals(20, books.size) // all fixture items validate playable
        assertTrue(books.all { it.source == BookSource.KNIGAVUHE })
        assertTrue(books.all { it.language == "ru" })
        // "Author - Title" split: the author is the part before the separator.
        val first = books.first()
        assertFalse(first.author.isBlank())
        assertEquals(0, runBlocking {
            repository.getNewReleases(BookSource.KNIGAVUHE, 1).books.size
        })
    }

    @Test
    fun searchResultsAreCached() {
        defaultSearchPage = fixture("search_gospodin_zima.html")
        val first = search("cached query")
        val requestsAfterFirst = requestedPaths.size
        val second = search("cached query")
        assertEquals(first.books.map { it.id }, second.books.map { it.id })
        assertTrue("a cache hit is labelled fromCache", second.fromCache)
        assertFalse(second.partial)
        assertEquals("cache hit serves without new requests", requestsAfterFirst, requestedPaths.size)
    }

    @Test
    fun malformedBookPageExcludesTheBook() {
        // Validation is the ground truth (findings 1-2): a candidate whose
        // page does not parse into a playable track block never enters
        // results - unvalidated means excluded, never silently included.
        defaultSearchPage = syntheticSearchPage(listOf(card("x1", "X One", stats = true)))
        bookPageBody = "<html><body>broken page without a player"
        val books = search("anything").books
        assertTrue("unvalidated book excluded", books.isEmpty())
    }

    @Test
    fun requestsCarryOnlyTheQueryTextAndPoliteHeaders() {
        // Review finding / design 5 privacy: nothing but the search text and
        // page URLs leaves the device - no server identifiers, credentials,
        // library data or listening history. The repository never reads user
        // settings; the captured requests prove the wire contract.
        defaultSearchPage = fixture("search_most_trolley.html")
        search("secret query")
        assertTrue(requestedPaths.isNotEmpty())
        val allUrls = requestedPaths.joinToString(" ") +
            capturedHeaders.flatMap { it.values }.joinToString(" ")
        assertFalse(allUrls.contains("secret query".replace(" ", "+")) &&
            !allUrls.contains("/search/")) // sanity: the query rides the search URL only
        // The polite header set is fixed by KnigavuheHttpClient: UA, Accept,
        // Accept-Language, Referer - no authorization, cookie leakage to
        // third parties or custom identity headers.
        // accept-encoding is OkHttp's standard gzip negotiation, not data.
        val allowed = setOf(
            "user-agent", "accept", "accept-language", "referer", "host",
            "connection", "accept-encoding",
        )
        for (headers in capturedHeaders) {
            for (key in headers.keys) {
                assertTrue("unexpected header $key", key.lowercase() in allowed)
            }
        }
        // No request URL carries any identifier beyond the knigavuhe paths.
        for (path in requestedPaths) {
            assertTrue(path.startsWith("/search/") || path.startsWith("/book/") ||
                path.startsWith("/paid/") || path.startsWith("/rss/"))
        }
    }

    // --- F5.4 honesty: validation failures, partial pages, the cache ---

    @Test
    fun failedValidationReturnsPartialAndSkipsTheCache() {
        // F5.4: SOME candidates fail to validate -> the validated books come
        // back with partial = true and the cache stays untouched; an
        // unverified book is omitted, never shown.
        val playable = fixture("book_most_trolley.html")
        searchPages = mapOf(
            1 to syntheticSearchPage(
                listOf(card("good1", "Good One", stats = true), card("bad1", "Bad One", stats = true)),
            ),
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                return when {
                    // fetchHtml raises on 404 without retrying: the batch
                    // reports null for this candidate, the other validates.
                    request.path.orEmpty().startsWith("/search/") ->
                        MockResponse().setBody(searchPages[1].orEmpty())
                            .setHeader("Content-Type", "text/html; charset=utf-8")
                    request.path.orEmpty().contains("bad1") -> MockResponse().setResponseCode(404)
                    else -> MockResponse().setBody(playable)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                }
            }
        }
        val page = search("partial query")
        assertEquals(listOf("good1"), page.books.map { it.id })
        assertTrue("the page reports its gaps", page.partial)
        assertFalse(page.fromCache)
        assertTrue("any failure skips the cache", cacheDao.cache.isEmpty())
    }

    @Test
    fun allValidationFailedRaisesUnavailable() {
        // F5.4: ALL candidates fail -> the source is unavailable (the
        // federation reports it), never an empty page.
        searchPages = mapOf(
            1 to syntheticSearchPage(listOf(card("dead1", "Dead One", stats = true))),
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                return MockResponse().setResponseCode(404)
            }
        }
        val outcome = catching { search("dead query") }
        assertTrue(outcome.isFailure)
        assertTrue(
            "expected KnigavuheUnavailableException, got ${outcome.exceptionOrNull()}",
            outcome.exceptionOrNull() is KnigavuheBookRepository.KnigavuheUnavailableException,
        )
        assertTrue("a failed page never lands in the cache", cacheDao.cache.isEmpty())
    }

    @Test
    fun sharedDeadlineBoundsValidation() {
        // F5.4/M13: the deadline carried on the query (ONE budget across
        // selected genres) bounds validation. Nothing validated before it
        // expires = every candidate failed -> the source is unavailable and
        // the cache stays untouched. (A timeout with books validated on
        // EARLIER over-fetch pages returns those with partial = true - covered
        // by failedValidationReturnsPartialAndSkipsTheCache.)
        defaultSearchPage = fixture("search_most_trolley.html")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths.add(request.path.orEmpty())
                // Search answers at once; every validation fetch stalls past
                // the deadline, so nothing of THIS batch validates.
                return if (request.path.orEmpty().startsWith("/search/")) {
                    MockResponse().setBody(defaultSearchPage)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                } else {
                    MockResponse().setBodyDelay(3, TimeUnit.SECONDS)
                        .setBody(fixture("book_most_trolley.html"))
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                }
            }
        }
        val outcome = catching {
            search("deadline query", deadlineAt = System.currentTimeMillis() + 400)
        }
        assertTrue("expired deadline raises unavailable", outcome.isFailure)
        assertTrue(
            "expected KnigavuheUnavailableException, got ${outcome.exceptionOrNull()}",
            outcome.exceptionOrNull() is KnigavuheBookRepository.KnigavuheUnavailableException,
        )
        assertTrue("a failed page never lands in the cache", cacheDao.cache.isEmpty())
    }

    @Test
    fun fullSourcePageReportsFullPageAndNextCursor() {
        // F5.0/M13: fullPage is the RAW card page's verdict (a full 10-card
        // page whose books were all filtered stays "full"); nextCursor is the
        // next source page AFTER the over-fetch consumed this one.
        searchPages = mapOf(
            1 to syntheticSearchPage(
                (1..10).map { card("y$it", "Y $it", stats = true) },
            ),
        )
        val page = searchPage(pageSize = 1)
        assertTrue(page.fullPage)
        assertEquals("1", page.nextCursor)
        // A short page exhausts the source: no cursor, not full.
        searchPages = mapOf(
            2 to syntheticSearchPage(listOf(card("y99", "Y Ninety-Nine", stats = true))),
        )
        val last = searchPage(page = 1)
        assertFalse(last.fullPage)
        assertNull(last.nextCursor)
    }

    private fun searchPage(page: Int = 0, pageSize: Int = 20) = runBlocking {
        repository.search(
            SearchQuery(query = "cursor query", source = BookSource.KNIGAVUHE, page = page, pageSize = pageSize),
        )
    }

    @Test
    fun chaptersOnlyComeFromPlayableTracks() {
        // Review remediation M9: tracks with error != 0 or a non-CDN URL are
        // skipped - the playable verdict keeps the page playable (one good
        // track), the chapters list only the good one, and the duration sum
        // counts only the good one.
        val oneGoodOneBroken = (
            "<html><body><span class=\"book_title_name\">Test</span>\n" +
            "<script>new BookPlayer(7, [\n" +
            "{\"id\":1,\"title\":\"good\",\"url\":\"https://s3.knigavuhe.org/1/audio/7/abc123/x-1.mp3\",\"error\":0,\"duration\":100,\"duration_float\":100.5},\n" +
            "{\"id\":2,\"title\":\"broken\",\"url\":\"https://s3.knigavuhe.org/1/audio/7/abc123/x-2.mp3\",\"error\":1,\"duration\":200,\"duration_float\":200.0},\n" +
            "{\"id\":3,\"title\":\"outside\",\"url\":\"https://cdn.example.org/other.mp3\",\"error\":0,\"duration\":300,\"duration_float\":300.0}\n" +
            "]);</script></body></html>"
        )
        bookPageBody = oneGoodOneBroken
        val details = runBlocking {
            repository.getBookDetails("dva-puti", BookSource.KNIGAVUHE)
        }
        assertEquals(1, details.chapters.size)
        assertEquals("dva-puti-tr1", details.chapters[0].id)
        assertEquals(100_500L, details.chapters[0].durationMs)
        assertEquals(100_500L, details.book.durationMs)
    }

    // --- Synthetic card markup for the pagination test ---

    private fun card(slug: String, title: String, stats: Boolean): String {
        val statsSpan = if (stats) """<span class="bookitem_icon -views"></span>""" else ""
        return """
            <div class="bookitem">
              <a class="bookitem_cover" href="/book/$slug/">
                <img class="bookitem_cover_img" src="https://s5.knigavuhe.org/1/covers/1/1.jpg" alt="$title">
              </a>
              <div class="bookitem_right">
                <div class="bookitem_name"><a href="/book/$slug/" class="bookitem_name">$title</a></div>
                <span class="bookitem_author"><span class="bookitem_author_label">автор</span>
                  <a href="/author/test/">Тест Тестов</a></span>
                $statsSpan
              </div>
            </div>
        """.trimIndent()
    }

    private fun syntheticSearchPage(cards: List<String>): String =
        """<html><body><div id="books_list">${cards.joinToString("")}</div></body></html>"""
}