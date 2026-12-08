package org.readaloud.app.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.repository.BookRepository

/**
 * The F2.2 single-fallback tests (review remediation plan A28): offline and
 * online-failure behavior live in [BookRepositoryRouter], built here from
 * interface fakes on the JVM.
 */
class BookRepositoryRouterTest {

    private class FakeNetworkMonitor(var online: Boolean) : NetworkMonitor {
        override val isOnline = flowOf(online)
        override fun isCurrentlyOnline(): Boolean = online
        override fun isOnWifi(): Boolean = true
    }

    /** Per-source configurable delegate: throws on demand, answers cached details. */
    private class StubRepository(
        var throwOnDetails: Exception? = null,
        private val details: BookDetails? = null,
    ) : BookRepository {
        var detailsCalled = 0

        override suspend fun search(query: SearchQuery): List<Book> = emptyList()

        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
            detailsCalled++
            throwOnDetails?.let { throw it }
            return details ?: throw IllegalStateException("no details configured")
        }

        override suspend fun getNewReleases(source: BookSource, page: Int): List<Book> = emptyList()

        override fun getBookmarks(): Flow<List<Book>> = flowOf(emptyList())

        override suspend fun setBookmarked(book: Book, bookmarked: Boolean) = Unit

        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
            details?.book

        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? = details
    }

    private fun book(id: String = "b1") = Book(id = id, source = BookSource.LIBRIVOX, title = "T", author = "A")

    private fun chapters(id: String = "b1", count: Int): BookDetails =
        BookDetails(
            book = book(id),
            chapters = (1..count).map { i ->
                Chapter("$id-ch$i", id, BookSource.LIBRIVOX, i, "Chapter $i", "https://example.test/$i.mp3")
            },
        )

    /** Builds the router with LIBRIVOX as the behaving delegate; the rest throw. */
    private fun router(
        librivox: StubRepository,
        monitor: FakeNetworkMonitor,
    ): BookRepositoryRouter = BookRepositoryRouter(
        librivox,
        StubRepository(throwOnDetails = RuntimeException("unused")),
        StubRepository(throwOnDetails = RuntimeException("unused")),
        StubRepository(throwOnDetails = RuntimeException("unused")),
        StubRepository(throwOnDetails = RuntimeException("unused")),
        monitor,
    )

    @Test
    fun offlineReturnsCachedDetailsImmediately() = runTest {
        val cached = chapters(count = 3)
        val librivox = StubRepository(details = cached)
        val router = router(librivox, FakeNetworkMonitor(online = false))

        val details = router.getBookDetails("b1", BookSource.LIBRIVOX)

        assertEquals(3, details.chapters.size)
        assertTrue("offline details are flagged as cache", details.fromCache)
        assertEquals("no network call offline", 0, librivox.detailsCalled)
    }

    @Test
    fun offlineWithoutCacheThrows() = runTest {
        val router = router(StubRepository(details = null), FakeNetworkMonitor(online = false))
        val error = runCatchingLikeSuspend {
            router.getBookDetails("b1", BookSource.LIBRIVOX)
        }
        assertTrue(error is BookRepositoryRouter.BookUnavailableOfflineException)
    }

    private inline fun runCatchingLikeSuspend(block: () -> Unit): Throwable =
        try {
            block()
            error("expected a failure")
        } catch (t: Throwable) {
            t
        }

    @Test
    fun onlineFailureFallsBackToCachedDetailsWithChapters() = runTest {
        val cached = chapters(count = 2)
        val librivox = StubRepository(
            throwOnDetails = java.io.IOException("server down"),
            details = cached,
        )
        val router = router(librivox, FakeNetworkMonitor(online = true))

        val details = router.getBookDetails("b1", BookSource.LIBRIVOX)

        assertEquals(2, details.chapters.size)
        assertTrue(details.fromCache)
        assertEquals("the delegate WAS called (online)", 1, librivox.detailsCalled)
    }

    @Test
    fun onlineFailureWithEmptyCachedChaptersRethrows() = runTest {
        val cachedEmpty = BookDetails(book = book(), chapters = emptyList())
        val librivox = StubRepository(
            throwOnDetails = LibriVoxBookRepository.BookNotfoundException("b1"),
            details = cachedEmpty,
        )
        val router = router(librivox, FakeNetworkMonitor(online = true))

        val error = runCatchingLikeSuspend { router.getBookDetails("b1", BookSource.LIBRIVOX) }
        assertTrue("the original 404 must propagate", error is LibriVoxBookRepository.BookNotfoundException)
    }

    @Test
    fun onlineFailureWithoutCacheRethrows() = runTest {
        val librivox = StubRepository(
            throwOnDetails = java.io.IOException("server down"),
            details = null,
        )
        val router = router(librivox, FakeNetworkMonitor(online = true))

        val error = runCatchingLikeSuspend { router.getBookDetails("b1", BookSource.LIBRIVOX) }
        assertTrue(error is java.io.IOException)
        assertFalse(error is BookRepositoryRouter.BookUnavailableOfflineException)
    }

    @Test
    fun cancellationIsNotSwallowedByTheFallback() = runTest {
        val librivox = StubRepository(
            throwOnDetails = CancellationException("caller cancelled"),
            details = chapters(count = 2),
        )
        val router = router(librivox, FakeNetworkMonitor(online = true))

        val error = runCatchingLikeSuspend { router.getBookDetails("b1", BookSource.LIBRIVOX) }
        assertTrue("cancellation must propagate, not fall back", error is CancellationException)
    }

    @Test
    fun timeoutOfANestedWithTimeoutIsAFailureNotACancellation() = runTest {
        // The real exception instance (its constructor is internal): a nested
        // withTimeout's timeout is a FAILURE of the block, so the router must
        // fall back to the cache instead of propagating the cancellation.
        val nestedTimeout = try {
            kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.delay(100) }
            error("unreachable")
        } catch (t: TimeoutCancellationException) {
            t
        }
        val librivox = StubRepository(
            throwOnDetails = nestedTimeout,
            details = chapters(count = 2),
        )
        val router = router(librivox, FakeNetworkMonitor(online = true))

        val details = router.getBookDetails("b1", BookSource.LIBRIVOX)
        assertEquals(2, details.chapters.size)
    }

    @Test
    fun successPassesThroughUnflagged() = runTest {
        val fresh = chapters(count = 4)
        val librivox = StubRepository(details = fresh)
        val router = router(librivox, FakeNetworkMonitor(online = true))

        val details = router.getBookDetails("b1", BookSource.LIBRIVOX)

        assertFalse(details.fromCache)
        assertEquals(4, details.chapters.size)
        assertEquals("the LIBRIVOX delegate served", 1, librivox.detailsCalled)
    }

    @Test
    fun onlineSuccessWithoutChaptersFallsBackToCachedChapters() = runTest {
        // F1 review a425704 made a non-playable Knigavuhe page a SUCCESS with
        // an EMPTY chapter list - a downloaded book could not play online. The
        // router falls back to cached details that have chapters (gap b).
        val cached = chapters(count = 3)
        val knigavuhe = StubRepository(details = BookDetails(book = book(), chapters = emptyList()))
        val router = BookRepositoryRouter(
            // The LIBRIVOX slot serves the cached read (shared tables).
            StubRepository(details = cached),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            knigavuhe,
            FakeNetworkMonitor(online = true),
        )

        val details = router.getBookDetails("b1", BookSource.KNIGAVUHE)

        assertEquals(3, details.chapters.size)
        assertTrue("the fallback is a cached read", details.fromCache)
    }

    @Test
    fun onlineEmptySuccessWithoutCacheStaysEmpty() = runTest {
        // Never cached: the empty success must not turn into an error.
        val knigavuhe = StubRepository(details = BookDetails(book = book(), chapters = emptyList()))
        val router = BookRepositoryRouter(
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            knigavuhe,
            FakeNetworkMonitor(online = true),
        )

        val details = router.getBookDetails("ghost", BookSource.KNIGAVUHE)
        assertTrue(details.chapters.isEmpty())
        assertFalse(details.fromCache)
    }

    @Test
    fun offlineCachedReadDropsStaleDuplicateRows() = runTest {
        // Gap (a): the re-cache keeps stale DOWNLOADED rows (their ids left
        // the listing). The cached read mirrors the BookCache filter - one
        // row per position - so offline queues cannot carry a duplicate
        // chapter. The FRESH (not-downloaded) row wins the duplicate.
        val cachedWithStale = BookDetails(
            book = book(),
            chapters = listOf(
                Chapter("b1-ch1", "b1", BookSource.LIBRIVOX, 1, "Chapter One", "https://example.test/1.mp3"),
                Chapter("b1-ch2", "b1", BookSource.LIBRIVOX, 2, "Chapter Two", "https://example.test/2.mp3"),
                // The stale leftover: old id, downloaded, same position as ch2.
                Chapter(
                    "b1-old-ch2", "b1", BookSource.LIBRIVOX, 2, "Old Chapter Two",
                    "https://old.example.test/2.mp3", localPath = "/old/2.mp3",
                ),
            ),
        )
        val librivox = StubRepository(details = cachedWithStale)
        val router = router(librivox, FakeNetworkMonitor(online = false))

        val details = router.getBookDetails("b1", BookSource.LIBRIVOX)

        assertEquals("one row per position", listOf(1, 2), details.chapters.map { it.position })
        assertEquals("the fresh row survives, the stale one is dropped", "b1-ch2", details.chapters[1].id)
    }

    @Test
    fun offlineKeepsADownloadedRowWithoutAFreshDuplicate() = runTest {
        // A stale downloaded row whose position has NO fresh duplicate stays:
        // it carries the only playable local file for that chapter (the F4.6
        // reconciler owns its fate).
        val cachedWithStale = BookDetails(
            book = book(),
            chapters = listOf(
                Chapter("b1-ch1", "b1", BookSource.LIBRIVOX, 1, "Chapter One", "https://example.test/1.mp3"),
                Chapter(
                    "b1-old-ch2", "b1", BookSource.LIBRIVOX, 2, "Old Chapter Two",
                    "https://old.example.test/2.mp3", localPath = "/old/2.mp3",
                ),
            ),
        )
        val librivox = StubRepository(details = cachedWithStale)
        val router = router(librivox, FakeNetworkMonitor(online = false))

        val details = router.getBookDetails("b1", BookSource.LIBRIVOX)

        assertEquals(2, details.chapters.size)
        assertEquals("b1-old-ch2", details.chapters[1].id)
    }
}
