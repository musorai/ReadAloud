// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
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

    /** The F1.1 contract: INSERT OR IGNORE + targeted metadata update. */
    private class FakeBookDao : org.readaloud.app.data.local.db.dao.BookDao {
        val books = mutableMapOf<String, org.readaloud.app.data.local.db.entity.BookEntity>()
        override suspend fun insertOrIgnore(book: org.readaloud.app.data.local.db.entity.BookEntity) {
            books.putIfAbsent("${book.source}:${book.id}", book)
        }
        override suspend fun updateMetadata(
            id: String, source: String, title: String, author: String, genre: String?,
            description: String?, coverUrl: String?, durationMs: Long?, sourceUrl: String?,
            cachedAt: Long?, language: String?, languageNative: String?, narrator: String?,
            narrationType: String?, genres: String?, seriesName: String?, seriesId: String?,
            seriesPosition: String?, publishedYear: Int?, releaseDate: Long?, addedAt: Long?,
            workKey: String?, firstSeenAt: Long?,
        ) {
            books["$source:$id"]?.let { current ->
                books["$source:$id"] = current.copy(
                    title = title, author = author, genre = genre, description = description,
                    coverUrl = coverUrl, durationMs = durationMs, sourceUrl = sourceUrl,
                    cachedAt = cachedAt, language = language, languageNative = languageNative,
                    narrator = narrator, narrationType = narrationType, genres = genres,
                    seriesName = seriesName, seriesId = seriesId, seriesPosition = seriesPosition,
                    publishedYear = publishedYear, releaseDate = releaseDate, addedAt = addedAt,
                    workKey = workKey ?: current.workKey,
                    firstSeenAt = current.firstSeenAt ?: firstSeenAt,
                )
            }
        }
        override suspend fun cacheMetadata(book: org.readaloud.app.data.local.db.entity.BookEntity) {
            insertOrIgnore(book)
            updateMetadata(
                id = book.id, source = book.source, title = book.title, author = book.author,
                genre = book.genre, description = book.description, coverUrl = book.coverUrl,
                durationMs = book.durationMs, sourceUrl = book.sourceUrl, cachedAt = book.cachedAt,
                language = book.language, languageNative = book.languageNative,
                narrator = book.narrator, narrationType = book.narrationType, genres = book.genres,
                seriesName = book.seriesName, seriesId = book.seriesId,
                seriesPosition = book.seriesPosition, publishedYear = book.publishedYear,
                releaseDate = book.releaseDate, addedAt = book.addedAt, workKey = book.workKey,
                firstSeenAt = book.firstSeenAt,
            )
        }
        override suspend fun getById(bookId: String, source: String) = books["$source:$bookId"]
        override suspend fun getByIds(ids: List<String>, source: String, includeUnkeyed: Boolean) =
            ids.mapNotNull { getById(it, source)?.takeIf { book -> includeUnkeyed || book.workKey != null } }
        override fun observeBookmarks(): kotlinx.coroutines.flow.Flow<List<org.readaloud.app.data.local.db.entity.BookEntity>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun setBookmarked(bookId: String, source: String, bookmarked: Boolean) {}
        override suspend fun touchLastPlayed(bookId: String, source: String, timestamp: Long) {}
        override suspend fun setPinned(bookId: String, source: String, pinned: Boolean) {}
        override suspend fun setWorkKey(bookId: String, source: String, workKey: String) {}
        override suspend fun getByWorkKey(workKey: String): List<org.readaloud.app.data.local.db.entity.BookEntity> =
            books.values.filter { it.workKey == workKey }
        override suspend fun getByTitle(title: String): List<org.readaloud.app.data.local.db.entity.BookEntity> =
            books.values.filter { it.title.equals(title, ignoreCase = true) }
        override suspend fun delete(bookId: String, source: String) {}
        override fun observeBookmarkCount(): kotlinx.coroutines.flow.Flow<Int> = kotlinx.coroutines.flow.flowOf(0)
    }

    /** The F1.2 contract: download state survives, empty list is a no-op. */
    private class FakeChapterDao : org.readaloud.app.data.local.db.dao.ChapterDao {
        val chapters = mutableListOf<org.readaloud.app.data.local.db.entity.ChapterEntity>()
        override suspend fun insertOrIgnore(chapter: org.readaloud.app.data.local.db.entity.ChapterEntity) {
            if (chapters.none { it.id == chapter.id }) chapters.add(chapter)
        }
        override suspend fun updateChapterFields(
            bookId: String, source: String, chapterId: String, position: Int, title: String,
            audioUrl: String, durationMs: Long?, startOffsetMs: Long, urlResolvedAt: Long?,
            locked: Boolean, fullDurationMs: Long?,
        ) {
            chapters.replaceAll { current ->
                if (current.id == chapterId && current.bookId == bookId && current.bookSource == source) {
                    current.copy(
                        position = position, title = title, audioUrl = audioUrl,
                        durationMs = durationMs, startOffsetMs = startOffsetMs,
                        urlResolvedAt = urlResolvedAt ?: current.urlResolvedAt,
                        locked = locked, fullDurationMs = fullDurationMs,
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
        override suspend fun cacheChapters(
            bookId: String,
            source: String,
            chapters: List<org.readaloud.app.data.local.db.entity.ChapterEntity>,
        ) {
            if (chapters.isEmpty()) return
            chapters.forEach { insertOrIgnore(it) }
            chapters.forEach {
                updateChapterFields(
                    bookId = bookId, source = source, chapterId = it.id, position = it.position,
                    title = it.title, audioUrl = it.audioUrl, durationMs = it.durationMs,
                    startOffsetMs = it.startOffsetMs, urlResolvedAt = it.urlResolvedAt,
                    locked = it.locked, fullDurationMs = it.fullDurationMs,
                )
            }
            val incoming = chapters.map { it.id }.toSet()
            val stale = getChapters(bookId, source).map { it.id }.filter { it !in incoming }
            deleteStaleNotDownloaded(bookId, source, stale)
        }
        override suspend fun markStale(bookId: String, source: String, ids: List<String>) {
            chapters.replaceAll { current ->
                if (current.bookId == bookId && current.bookSource == source && current.id in ids) {
                    current.copy(isStale = true)
                } else {
                    current
                }
            }
        }
        override suspend fun getVisibleChapters(bookId: String, source: String) =
            chapters.filter { it.bookId == bookId && it.bookSource == source && !it.isStale }
        override fun observeChapters(bookId: String, source: String) =
            kotlinx.coroutines.flow.flowOf(chapters.filter { it.bookId == bookId && it.bookSource == source })
        override suspend fun getChapters(bookId: String, source: String) =
            chapters.filter { it.bookId == bookId && it.bookSource == source }
        override suspend fun getChapter(chapterId: String, bookId: String, source: String) =
            chapters.firstOrNull { it.id == chapterId && it.bookId == bookId && it.bookSource == source }
        override suspend fun findChapterOwner(chapterId: String) =
            chapters.firstOrNull { it.id == chapterId }?.let {
                org.readaloud.app.data.local.db.dao.ChapterOwner(it.bookId, it.bookSource)
            }
        override suspend fun updateDownloadStatus(
            chapterId: String,
            bookId: String,
            source: String,
            downloaded: Boolean,
            localPath: String?,
            timestamp: Long,
        ) {
            chapters.replaceAll { current ->
                if (current.id == chapterId && current.bookId == bookId && current.bookSource == source) {
                    current.copy(
                        isDownloaded = downloaded,
                        localPath = localPath,
                        downloadedAt = if (downloaded) timestamp else null,
                    )
                } else {
                    current
                }
            }
        }
        override suspend fun updateAudioUrl(chapterId: String, bookId: String, source: String, audioUrl: String, resolvedAt: Long) {
            chapters.replaceAll { current ->
                if (current.id == chapterId && current.bookId == bookId && current.bookSource == source) {
                    current.copy(audioUrl = audioUrl, urlResolvedAt = resolvedAt)
                } else {
                    current
                }
            }
        }
        override suspend fun countDownloaded(bookId: String, source: String) = 0
        override suspend fun deleteForBook(bookId: String, source: String) {}
        override fun observeAllDownloaded() =
            kotlinx.coroutines.flow.flowOf(emptyList<org.readaloud.app.data.local.db.entity.ChapterEntity>())
        override fun observeAllChapters() = kotlinx.coroutines.flow.flowOf(chapters)
        override fun observeBooksWithDownloads() =
            kotlinx.coroutines.flow.flowOf(emptyList<org.readaloud.app.data.local.db.entity.BookEntity>())
        override suspend fun getDownloadedRows() = chapters.filter { it.isDownloaded }
        override fun observeBookDownloadAggregates() =
            kotlinx.coroutines.flow.flowOf(emptyList<org.readaloud.app.data.local.db.dao.BookDownloadAggregate>())
        override fun observeDownloadedDistinctPaths() =
            kotlinx.coroutines.flow.flowOf(emptyList<org.readaloud.app.data.local.db.dao.DownloadedPathRow>())
        override fun observeAllDistinctPaths() = kotlinx.coroutines.flow.flowOf(emptyList<String>())
        override fun observeDownloadedBookCount() = kotlinx.coroutines.flow.flowOf(0)
    }

    /** The F1.3 contract: write-through, read back the persisted rows. */
    private class FakeBookCache(
        private val bookDao: FakeBookDao,
        private val chapterDao: FakeChapterDao,
    ) : org.readaloud.app.data.local.BookCache {
        override suspend fun cacheMetadataOnly(book: org.readaloud.app.domain.model.Book): org.readaloud.app.domain.model.BookDetails {
            bookDao.cacheMetadata(book.toEntity())
            return org.readaloud.app.domain.model.BookDetails(
                book = bookDao.getById(book.id, book.source.name)?.toDomain() ?: book,
                chapters = chapterDao.getChapters(book.id, book.source.name).map { it.toDomain() },
            )
        }
        override suspend fun cache(
            book: org.readaloud.app.domain.model.Book,
            chapters: List<org.readaloud.app.domain.model.Chapter>,
        ): org.readaloud.app.domain.model.BookDetails {
            bookDao.cacheMetadata(book.toEntity())
            chapterDao.cacheChapters(book.id, book.source.name, chapters.map { it.toEntity() })
            return org.readaloud.app.domain.model.BookDetails(
                book = bookDao.getById(book.id, book.source.name)?.toDomain() ?: book,
                chapters = chapterDao.getChapters(book.id, book.source.name).map { it.toDomain() },
            )
        }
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
        val client = KnigavuheHttpClient(baseUrl, okhttp3.OkHttpClient())
        val scraper = KnigavuheScraper(client, json, baseUrl)
        val bookDao = FakeBookDao()
        val chapterDao = FakeChapterDao()
        val repository = KnigavuheBookRepository(
            scraper, client, bookDao, chapterDao, FakeBookCache(bookDao, chapterDao),
            FakeSearchCacheDao(), json, KnigavuheSearchPageMemo(),
        )
        return KnigavuheEntityHandler(scraper, repository, KnigavuheSearchPageMemo())
    }
}
