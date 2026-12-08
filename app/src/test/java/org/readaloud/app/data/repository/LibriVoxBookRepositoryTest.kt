package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import retrofit2.HttpException
import retrofit2.Retrofit
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * The F2 review finding 7: a LibriVox 404 (nothing matches) arrives as an
 * HttpException, not as an empty feed - it must surface as
 * [LibriVoxBookRepository.BookNotfoundException] so the router propagates a
 * "not found" instead of a bare HTTP error. JVM-level, MockWebServer-backed;
 * the DAOs and the cache are throwing stubs because the 404 path touches only
 * the API.
 */
class LibriVoxBookRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: LibriVoxBookRepository

    private val cachedBooks = mutableListOf<Book>()

    private class ThrowingBookDao : BookDao {
        override suspend fun insertOrIgnore(book: BookEntity) = error("unused")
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
        ) = error("unused")

        override suspend fun getById(bookId: String, source: String): BookEntity? = error("unused")
        override fun observeBookmarks(): Flow<List<BookEntity>> = error("unused")
        override suspend fun setBookmarked(bookId: String, source: String, bookmarked: Boolean) = error("unused")
        override suspend fun touchLastPlayed(bookId: String, source: String, timestamp: Long) = error("unused")
        override suspend fun setPinned(bookId: String, source: String, pinned: Boolean) = error("unused")
        override suspend fun setWorkKey(bookId: String, source: String, workKey: String) = error("unused")
        override suspend fun delete(bookId: String, source: String) = error("unused")
        override fun observeBookmarkCount(): Flow<Int> = error("unused")
    }

    private class ThrowingChapterDao : ChapterDao {
        override suspend fun insertOrIgnore(chapter: ChapterEntity) = error("unused")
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
        ) = error("unused")

        override suspend fun deleteStaleNotDownloaded(bookId: String, source: String, ids: List<String>) = error("unused")
        override suspend fun markStale(bookId: String, source: String, ids: List<String>) = error("unused")
        override suspend fun getVisibleChapters(bookId: String, source: String): List<ChapterEntity> = error("unused")
        override fun observeChapters(bookId: String, source: String): Flow<List<ChapterEntity>> = error("unused")
        override suspend fun getChapters(bookId: String, source: String): List<ChapterEntity> = error("unused")
        override suspend fun getChapter(chapterId: String): ChapterEntity? = error("unused")
        override suspend fun updateDownloadStatus(chapterId: String, downloaded: Boolean, localPath: String?, timestamp: Long) = error("unused")
        override suspend fun updateAudioUrl(chapterId: String, audioUrl: String, resolvedAt: Long) = error("unused")
        override suspend fun countDownloaded(bookId: String, source: String): Int = error("unused")
        override suspend fun deleteForBook(bookId: String, source: String) = error("unused")
        override suspend fun clearDownloadState(bookId: String, source: String) = error("unused")
        override fun observeAllDownloaded(): Flow<List<ChapterEntity>> = error("unused")
        override fun observeAllChapters(): Flow<List<ChapterEntity>> = error("unused")
        override fun observeBooksWithDownloads(): Flow<List<BookEntity>> = error("unused")
    }

    private class ThrowingSearchCacheDao : SearchCacheDao {
        override suspend fun getFresh(key: String, minCachedAt: Long): SearchCacheEntity? = error("unused")
        override suspend fun getAny(key: String): SearchCacheEntity? = error("unused")
        override suspend fun upsert(entry: SearchCacheEntity) = error("unused")
        override suspend fun deleteExpired(maxAge: Long) = error("unused")
        override suspend fun clear() = error("unused")
    }

    /** Records what the repository cached; everything else fails loudly. */
    private inner class RecordingBookCache : BookCache {
        override suspend fun cache(book: Book, chapters: List<Chapter>): BookDetails {
            cachedBooks.add(book)
            return BookDetails(book = book, chapters = chapters)
        }
    }

    private class OfflineMonitor : NetworkMonitor {
        override val isOnline = flowOf(false)
        override fun isCurrentlyOnline(): Boolean = false
        override fun isOnWifi(): Boolean = false
    }

    /** No-op settings: getBookDetails never reads them on the JVM path under test. */
    private class StubSettings : org.readaloud.app.domain.repository.SettingsRepository {
        val state = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = state
        override suspend fun setEnabledSources(sources: List<String>) {}
        override suspend fun setSourceEnabled(sourceName: String, enabled: Boolean) {}
        override suspend fun addSkippedSeriesId(id: String) {}
        override suspend fun removeSkippedSeriesId(id: String) {}
        override suspend fun addPreferredLanguage(tag: String) {}
        override suspend fun removePreferredLanguage(tag: String) {}
        override suspend fun clearPreferredLanguages() {}
        override suspend fun setShelfHidden(typeName: String, visible: Boolean) {}
        override suspend fun clearHiddenShelves() {}
        override suspend fun restoreShelfDefaults() {}
        override suspend fun moveShelf(typeName: String, up: Boolean) {}
        override suspend fun setUpdateTypeMuted(typeName: String, muted: Boolean) {}
        override suspend fun setBrowseSort(sort: org.readaloud.app.domain.model.BrowseSort) {}
        override suspend fun setPlaybackSpeed(speed: Float) {}
        override suspend fun setSkipIntervalSeconds(seconds: Int) {}
        override suspend fun setCacheLimitBytes(bytes: Long) {}
        override suspend fun setAutoCleanup(enabled: Boolean) {}
        override suspend fun setAbsLibraryId(id: String) {}
        override suspend fun setAbsFolderId(id: String) {}
        override suspend fun setAbsLibrarySelection(libraryId: String, folderId: String) {}
        override suspend fun clearAbsConnection() {}
        override suspend fun setAbsWifiOnly(enabled: Boolean) {}
        override suspend fun setDownloadDestination(destination: org.readaloud.app.domain.model.DownloadDestination) {}
        override suspend fun setRememberDownloadDestination(remember: Boolean) {}
        override suspend fun setPreferredLanguages(languages: List<String>) {}
        override suspend fun setSkippedSeriesIds(ids: List<String>) {}
        override suspend fun addDismissedRecommendation(key: String) {}
        override suspend fun removeDismissedRecommendation(key: String) {}
        override suspend fun setEnrichmentEnabled(enabled: Boolean) {}
        override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) {}
        override suspend fun setShelfOrder(types: List<String>) {}
        override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setMutedUpdateTypes(types: List<String>) {}
        override suspend fun setUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest) {}
        override suspend fun setNarrationPreference(preference: org.readaloud.app.domain.model.NarrationPreference) {}
        override suspend fun lastDigestAt(): Long? = null
        override suspend fun setLastDigestAt(epochMs: Long) {}
    }

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(LibriVoxApi::class.java)
        repository = LibriVoxBookRepository(
            api = api,
            bookDao = ThrowingBookDao(),
            chapterDao = ThrowingChapterDao(),
            bookCache = RecordingBookCache(),
            searchCacheDao = ThrowingSearchCacheDao(),
            networkMonitor = OfflineMonitor(),
            json = json,
            settingsRepository = StubSettings(),
        )
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun http404MapsToBookNotFound() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("{\"error\":\"Audiobooks could not be found\"}"))

        val error = try {
            repository.getBookDetails("book-x", BookSource.LIBRIVOX)
            error("expected BookNotfoundException")
        } catch (e: LibriVoxBookRepository.BookNotfoundException) {
            e
        }
        assertEquals("book-x", error.bookId)
        assertTrue("nothing was cached on a 404", cachedBooks.isEmpty())
    }

    @Test
    fun otherHttpErrorsStayBare() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))

        val error = try {
            repository.getBookDetails("book-x", BookSource.LIBRIVOX)
            error("expected HttpException")
        } catch (e: HttpException) {
            e
        }
        assertEquals(500, error.code())
    }

    @Test
    fun successCachesTheBook() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(
                """
                {"books":[{
                    "id":"book-ok","title":"Some Book","language":"English",
                    "authors":[{"first_name":"A","last_name":"B"}],"genres":[],
                    "sections":[{"id":"book-ok-s1","title":"Chapter One",
                                 "listen_url":"https://example.test/a.mp3","playtime":"300","readers":[]}]
                }]}
                """.trimIndent(),
            ),
        )

        val details = repository.getBookDetails("book-ok", BookSource.LIBRIVOX)
        assertEquals("Some Book", details.book.title)
        assertEquals(1, details.chapters.size)
        assertEquals(listOf("book-ok"), cachedBooks.map { it.id })
    }
}
