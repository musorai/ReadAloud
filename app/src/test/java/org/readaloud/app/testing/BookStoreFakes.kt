// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.readaloud.app.data.local.BookCache
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.data.local.toEntity
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.Chapter

/**
 * Shared JVM fakes for repository unit tests (F1's fake contract, one copy
 * instead of one per file): the DAOs implement the F1 persistence rules and
 * [FakeBookCache] mirrors RoomBookCache's shape minus the transaction.
 */

/** The F1.1 contract: INSERT OR IGNORE + targeted metadata update. */
class FakeBookDao : BookDao {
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

    override suspend fun getByIds(ids: List<String>, source: String, includeUnkeyed: Boolean): List<BookEntity> =
        ids.mapNotNull { getById(it, source)?.takeIf { book -> includeUnkeyed || book.workKey != null } }
    override fun observeBookmarks(): Flow<List<BookEntity>> = flowOf(emptyList())
    override suspend fun setBookmarked(bookId: String, source: String, bookmarked: Boolean) {}
    override suspend fun touchLastPlayed(bookId: String, source: String, timestamp: Long) {}
    override suspend fun setPinned(bookId: String, source: String, pinned: Boolean) {}
    override suspend fun setWorkKey(bookId: String, source: String, workKey: String) {}
    override suspend fun getByWorkKey(workKey: String): List<BookEntity> =
        books.values.filter { it.workKey == workKey }
    override suspend fun getByTitle(title: String): List<BookEntity> =
        books.values.filter { it.title.equals(title, ignoreCase = true) }
    override suspend fun delete(bookId: String, source: String) {}
    override fun observeBookmarkCount(): Flow<Int> = flowOf(0)
}

/** Honours the F1.2 contract: download state survives, empty list is a no-op. */
class FakeChapterDao : ChapterDao {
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
        locked: Boolean,
        fullDurationMs: Long?,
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
                    isStale = false,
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
                locked = it.locked, fullDurationMs = it.fullDurationMs,
            )
        }
        val incoming = chapters.map { it.id }.toSet()
        val stale = getChapters(bookId, source).filter { it.id !in incoming }
        stale.forEach { entity ->
            deleteStaleNotDownloaded(bookId, source, listOf(entity.id))
            if (entity.isDownloaded) markStale(bookId, source, listOf(entity.id))
        }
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
    override suspend fun getVisibleChapters(bookId: String, source: String): List<ChapterEntity> =
        chapters.filter { it.bookId == bookId && it.bookSource == source && !it.isStale }
            .sortedBy { it.position }
    override fun observeChapters(bookId: String, source: String): Flow<List<ChapterEntity>> =
        flowOf(chapters.filter { it.bookId == bookId && it.bookSource == source })
    override suspend fun getChapters(bookId: String, source: String): List<ChapterEntity> =
        chapters.filter { it.bookId == bookId && it.bookSource == source }
            .sortedBy { it.position }
    override suspend fun getChapter(chapterId: String, bookId: String, source: String): ChapterEntity? =
        chapters.firstOrNull { it.id == chapterId && it.bookId == bookId && it.bookSource == source }
    override suspend fun findChapterOwner(chapterId: String): org.readaloud.app.data.local.db.dao.ChapterOwner? =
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
    override suspend fun countDownloaded(bookId: String, source: String): Int = 0
    override suspend fun deleteForBook(bookId: String, source: String) {}
    override fun observeAllDownloaded(): Flow<List<ChapterEntity>> = flowOf(emptyList())
    override fun observeAllChapters(): Flow<List<ChapterEntity>> = flowOf(chapters)
    override fun observeBooksWithDownloads(): Flow<List<BookEntity>> = flowOf(emptyList())
    // F4 additions (review remediation plan F4.6/F4.7): the reconciler's
    // missing-file pass and the per-book SQL aggregates of the downloads list.
    override suspend fun getDownloadedRows(): List<ChapterEntity> =
        chapters.filter { it.isDownloaded }
    override fun observeBookDownloadAggregates(): Flow<List<org.readaloud.app.data.local.db.dao.BookDownloadAggregate>> =
        flowOf(emptyList())
    override fun observeDownloadedDistinctPaths(): Flow<List<org.readaloud.app.data.local.db.dao.DownloadedPathRow>> =
        flowOf(emptyList())
    override fun observeAllDistinctPaths(): Flow<List<String>> = flowOf(emptyList())
    override fun observeDownloadedBookCount(): Flow<Int> = flowOf(0)
}

/**
 * The JVM fake for the F1.3 contract: writes book + chapters through the
 * fake DAOs and returns the rows read back (the same shape RoomBookCache
 * has, minus the transaction).
 */
class FakeBookCache(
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

    override suspend fun cacheMetadataOnly(book: Book): BookDetails {
        bookDao.cacheMetadata(book.toEntity())
        // Chapter rows deliberately untouched (LIBROFM provider design 9):
        // the read-back mirrors RoomBookCache.cacheMetadataOnly.
        return BookDetails(
            book = bookDao.getById(book.id, book.source.name)?.toDomain() ?: book,
            chapters = chapterDao.getChapters(book.id, book.source.name).map { it.toDomain() },
        )
    }
}
