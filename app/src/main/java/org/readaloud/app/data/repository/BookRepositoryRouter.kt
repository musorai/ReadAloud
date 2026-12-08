package org.readaloud.app.data.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.di.AbsRepository
import org.readaloud.app.di.AknigaRepository
import org.readaloud.app.di.InternetArchiveRepository
import org.readaloud.app.di.KnigavuheRepository
import org.readaloud.app.di.LibriVoxRepository
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.util.catching
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Routes [BookRepository] calls to the per-source implementation. Bookmarks and
 * cached books live in shared Room tables, so those are source-agnostic and served
 * by either delegate.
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
    private val networkMonitor: NetworkMonitor,
) : BookRepository {

    private fun repo(source: BookSource): BookRepository = when (source) {
        BookSource.LIBRIVOX -> librivox
        BookSource.AKNINGA -> akniga
        BookSource.ABS_SERVER -> audiobookshelf
        BookSource.INTERNET_ARCHIVE -> internetArchive
        BookSource.KNIGAVUHE -> knigavuhe
    }

    override suspend fun search(query: SearchQuery): List<Book> = repo(query.source).search(query)

    override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
        if (!networkMonitor.isCurrentlyOnline()) {
            // Offline: cached details immediately (no timeout wait).
            return cachedDetails(bookId, source)
                ?: throw BookUnavailableOfflineException(bookId, source)
        }
        val fetched = catching { repo(source).getBookDetails(bookId, source) }
        val online = fetched.getOrNull()
        if (online != null && online.chapters.isNotEmpty()) return online
        // Two cases share the cached fallback:
        // - an online FAILURE (any non-cancellation cause); and
        // - an online SUCCESS without chapters - since the F1 review fixes a
        //   non-playable Knigavuhe page is a SUCCESS with an empty list, which
        //   would strand a downloaded book that has playable cached chapters.
        // Without usable cached details the original outcome propagates: a
        // fetch failure rethrows, an empty success stays an empty success.
        val cached = cachedDetails(bookId, source)?.takeIf { it.chapters.isNotEmpty() }
        if (cached != null) return cached
        online?.let { return it }
        throw fetched.exceptionOrNull() ?: BookUnavailableOfflineException(bookId, source)
    }

    override suspend fun getNewReleases(source: BookSource, page: Int): List<Book> =
        repo(source).getNewReleases(source, page)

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
     * these rows in shared tables, so any one of them serves the read.
     * Stale downloaded rows left by a re-scan (their ids left the current
     * listing) are filtered out the same way the BookCache read-back filters
     * them (F1 review fixes) - see [withoutStaleDuplicates].
     */
    private suspend fun cachedDetails(bookId: String, source: BookSource): BookDetails? =
        catching { librivox.getCachedDetails(bookId, source) }.getOrNull()?.let { details ->
            details.copy(
                chapters = withoutStaleDuplicates(details.chapters),
                fromCache = true,
            )
        }

    /**
     * One row per position survives. The re-cache keeps stale rows only when
     * they are downloaded, so a NOT-downloaded row is always from the CURRENT
     * listing: when a stale downloaded row duplicates a fresh row's position,
     * the fresh row wins (the same outcome as the BookCache read-back, which
     * shows only the incoming listing's rows). When every row of a position is
     * downloaded (the fresh id was re-downloaded), the first row is kept - any
     * of them is a real, playable file.
     */
    private fun withoutStaleDuplicates(chapters: List<Chapter>): List<Chapter> =
        chapters.groupBy { it.position }.flatMap { (_, group) ->
            if (group.size <= 1) {
                group
            } else {
                val fresh = group.filter { it.localPath == null }
                listOf(fresh.firstOrNull() ?: group.first())
            }
        }.sortedBy { it.position }

    /** Offline and nothing cached: an IOException so detail screens map it to the network error kind. */
    class BookUnavailableOfflineException(bookId: String, source: BookSource) :
        IOException("Book $bookId (${source.name}) is unavailable offline")
}
