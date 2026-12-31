// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.di.AbsRepository
import org.readaloud.app.di.AknigaRepository
import org.readaloud.app.di.InternetArchiveRepository
import org.readaloud.app.di.KnigavuheRepository
import org.readaloud.app.di.LibriVoxRepository
import org.readaloud.app.di.YoutubeRepository
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.util.catching
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Routes [BookRepository] calls to the per-source implementation. Bookmarks and
 * cached books live in shared Room tables, so those are source-agnostic and served
 * by either delegate. `search`/`getNewReleases` pass the per-source
 * [SourcePage] through unchanged (review remediation F5.0).
 *
 * The detail fallback lives HERE, in one place (review remediation plan F2.2,
 * finding A28 - the per-repository fallbacks were divergent: akniga and
 * Knigavuhe had none, the ABS catch was bypassed by `AbsUnreachableException`,
 * and LibriVox/IA skipped `HttpException`). The delegates take the
 * repositories by interface (source qualifiers in DI), so JVM tests can build
 * the router.
 *
 * - Offline: cached details come back at once, without a network wait.
 * - Online failure (any non-cancellation cause): cached details with chapters
 *   stand in, flagged [BookDetails.fromCache]; without a cached fallback the
 *   original error propagates (a 404 must not masquerade as a cache hit).
 */
@Singleton
class BookRepositoryRouter @Inject constructor(
    @LibriVoxRepository private val librivox: BookRepository,
    @AknigaRepository private val akniga: BookRepository,
    @AbsRepository private val audiobookshelf: BookRepository,
    @InternetArchiveRepository private val internetArchive: BookRepository,
    @KnigavuheRepository private val knigavuhe: BookRepository,
    @org.readaloud.app.di.YandexBooksRepository private val yandexBooks: BookRepository,
    @org.readaloud.app.di.LibroFmRepository private val libroFm: BookRepository,
    @org.readaloud.app.di.LitresRepository private val litres: BookRepository,
    private val networkMonitor: NetworkMonitor,
    @YoutubeRepository private val youtube: BookRepository,
) : BookRepository {

    private fun repo(source: BookSource): BookRepository = when (source) {
        BookSource.LIBRIVOX -> librivox
        BookSource.AKNINGA -> akniga
        BookSource.ABS_SERVER -> audiobookshelf
        BookSource.INTERNET_ARCHIVE -> internetArchive
        BookSource.KNIGAVUHE -> knigavuhe
        BookSource.YANDEX_BOOKS -> yandexBooks
        BookSource.LIBRO_FM -> libroFm
        BookSource.LITRES -> litres
        BookSource.YOUTUBE -> youtube
    }

    override suspend fun search(query: SearchQuery): SourcePage = repo(query.source).search(query)

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        if (!networkMonitor.isCurrentlyOnline()) {
            // Offline: cached details immediately (no timeout wait).
            return cachedDetails(bookId, source)
                ?: throw BookUnavailableOfflineException(bookId, source)
        }
        val fetched = catching { repo(source).getBookDetails(bookId, source) }
        val online = fetched.getOrNull()
        if (online != null && online.chapters.isNotEmpty()) return online
        // LIBRO_FM merge (LIBROFM provider design 9 step 3, plan L2.6): a
        // fresh online success with an empty chapter list and existing
        // downloaded rows returns the FRESH details with the downloaded
        // chapters merged in - the cached details OBJECT is never returned
        // for an online success (it would discard the fresh entitlement
        // tier on an owned->unowned transition, the plan review's blocker).
        // Without downloaded rows the fresh result stands (honest empty).
        if (online != null && source == BookSource.LIBRO_FM) {
            val cachedForMerge = cachedDetails(bookId, source)
            val downloaded = cachedForMerge?.chapters?.filter { it.localPath != null }.orEmpty()
            return if (downloaded.isNotEmpty()) online.copy(chapters = downloaded) else online
        }
        // Two cases share the cached fallback:
        // - an online FAILURE (any non-cancellation cause); and
        // - an online SUCCESS without chapters - since the F1 review fixes a
        //   non-playable Knigavuhe page is a SUCCESS with an empty list.
        // For the EMPTY-SUCCESS case only DOWNLOADED cached chapters are
        // usable (second re-check, finding 1): the not-downloaded rows of a
        // no-longer-playable page carry dead URLs - they would queue, fail,
        // rebuild from this same cache and pause again, looping forever. When
        // nothing downloaded remains, the online result stands. For a FAILURE
        // the cached listing stands in for the detail page as before. Without
        // any usable cache the original outcome propagates.
        val cached = cachedDetails(bookId, source)
        val usable = when {
            cached == null -> null
            online != null -> cached.copy(chapters = cached.chapters.filter { it.localPath != null })
            else -> cached
        }?.takeIf { it.chapters.isNotEmpty() }
        if (usable != null) return usable
        online?.let { return it }
        throw fetched.exceptionOrNull() ?: BookUnavailableOfflineException(bookId, source)
    }

    override suspend fun getNewReleases(
        source: BookSource,
        page: Int,
        languageOverride: List<String>?,
    ): SourcePage =
        repo(source).getNewReleases(source, page, languageOverride)

    override suspend fun getPopularFreeFeed(source: BookSource, page: Int): SourcePage =
        repo(source).getPopularFreeFeed(source, page)

    override fun getBookmarks(): Flow<List<Book>> = librivox.getBookmarks()

    override suspend fun setBookmarked(book: Book, bookmarked: Boolean) =
        librivox.setBookmarked(book, bookmarked)

    override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
        librivox.getCachedBook(bookId, source)

    override suspend fun getCachedDetails(bookId: String, source: BookSource) =
        librivox.getCachedDetails(bookId, source)

    /**
     * The shared Room read-back (F1.3): user-owned fields, download state and
     * the local paths of downloaded chapters ride along. The delegates keep
     * these rows in shared tables, so any one of them serves the read. The
     * rows are the VISIBLE listing only: since the F2 review fixes (findings
     * 5/6) the re-cache marks kept stale rows (chapters.is_stale) and
     * [ChapterDao.getVisibleChapters] - the shared read the delegates use -
     * excludes them, so an offline queue can never carry a duplicate or dead
     * chapter (the same rule the BookCache read-back applies).
     */
    private suspend fun cachedDetails(bookId: String, source: BookSource): BookDetails? =
        catching { librivox.getCachedDetails(bookId, source) }.getOrNull()?.let { details ->
            details.copy(fromCache = true)
        }

    /** Offline and nothing cached: an IOException so detail screens map it to the network error kind. */
    class BookUnavailableOfflineException(bookId: String, source: BookSource) :
        IOException("Book $bookId (${source.name}) is unavailable offline")
}
