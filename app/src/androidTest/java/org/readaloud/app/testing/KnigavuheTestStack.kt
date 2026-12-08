package org.readaloud.app.testing

import kotlinx.serialization.json.Json
import org.readaloud.app.data.repository.KnigavuheBookRepository
import org.readaloud.app.data.repository.KnigavuheEntityHandler
import org.readaloud.app.data.repository.KnigavuheSearchPageMemo
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper

/**
 * Test-only construction helpers for the Knigavuhe stack (review remediation
 * F5.4 wired the entity handler to the validating repository, so a handler
 * needs its repository and the shared search-page memo).
 *
 * The DAOs are the same in-memory fakes the JVM repository tests use; they
 * are never asserted on, they satisfy the repository's persistence
 * boundaries.
 */
object KnigavuheTestStack {

    private class FakeBookDao : org.readaloud.app.data.local.db.dao.BookDao {
        val books = mutableMapOf<String, org.readaloud.app.data.local.db.entity.BookEntity>()
        override suspend fun upsert(book: org.readaloud.app.data.local.db.entity.BookEntity) {
            books["${book.source}:${book.id}"] = book
        }
        override suspend fun getById(bookId: String, source: String) = books["$source:$bookId"]
        override fun observeBookmarks(): kotlinx.coroutines.flow.Flow<List<org.readaloud.app.data.local.db.entity.BookEntity>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun setBookmarked(bookId: String, source: String, bookmarked: Boolean) {}
        override suspend fun touchLastPlayed(bookId: String, source: String, timestamp: Long) {}
        override suspend fun setPinned(bookId: String, source: String, pinned: Boolean) {}
        override suspend fun delete(bookId: String, source: String) {}
        override fun observeBookmarkCount(): kotlinx.coroutines.flow.Flow<Int> = kotlinx.coroutines.flow.flowOf(0)
    }

    private class FakeChapterDao : org.readaloud.app.data.local.db.dao.ChapterDao {
        val chapters = mutableListOf<org.readaloud.app.data.local.db.entity.ChapterEntity>()
        override suspend fun upsertAll(chapters: List<org.readaloud.app.data.local.db.entity.ChapterEntity>) {
            this.chapters.removeAll { c -> chapters.any { it.id == c.id && it.bookSource == c.bookSource } }
            this.chapters.addAll(chapters)
        }
        override fun observeChapters(bookId: String, source: String) =
            kotlinx.coroutines.flow.flowOf(chapters.filter { it.bookId == bookId && it.bookSource == source })
        override suspend fun getChapters(bookId: String, source: String) =
            chapters.filter { it.bookId == bookId && it.bookSource == source }
        override suspend fun getChapter(chapterId: String) = chapters.firstOrNull { it.id == chapterId }
        override suspend fun updateDownloadStatus(chapterId: String, downloaded: Boolean, localPath: String?, timestamp: Long) {}
        override suspend fun updateAudioUrl(chapterId: String, audioUrl: String, resolvedAt: Long) {}
        override suspend fun countDownloaded(bookId: String, source: String) = 0
        override suspend fun deleteForBook(bookId: String, source: String) {}
        override fun observeAllDownloaded() =
            kotlinx.coroutines.flow.flowOf(emptyList<org.readaloud.app.data.local.db.entity.ChapterEntity>())
        override fun observeAllChapters() = kotlinx.coroutines.flow.flowOf(chapters)
        override fun observeBooksWithDownloads() =
            kotlinx.coroutines.flow.flowOf(emptyList<org.readaloud.app.data.local.db.entity.BookEntity>())
    }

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

    /**
     * The Knigavuhe entity handler over [baseUrl] (default: the real site's
     * client when a test wires no server), backed by the validating
     * repository over fake DAOs.
     */
    fun handler(
        json: Json = Json { ignoreUnknownKeys = true },
        baseUrl: String = KnigavuheHttpClient.BASE_URL,
    ): KnigavuheEntityHandler {
        val client = KnigavuheHttpClient(baseUrl)
        val scraper = KnigavuheScraper(client, json, baseUrl)
        val repository = KnigavuheBookRepository(
            scraper, client, FakeBookDao(), FakeChapterDao(), FakeSearchCacheDao(), json,
            KnigavuheSearchPageMemo(),
        )
        return KnigavuheEntityHandler(scraper, repository, KnigavuheSearchPageMemo())
    }
}
