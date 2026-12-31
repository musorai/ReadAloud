// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
        override val isOnWifiFlow = kotlinx.coroutines.flow.flowOf(true)
        override fun isCurrentlyOnline(): Boolean = online
        override fun isOnWifi(): Boolean = true
    }

    /** Per-source configurable delegate: throws on demand, answers cached details. */
    private class StubRepository(
        var throwOnDetails: Exception? = null,
        private val details: BookDetails? = null,
    ) : BookRepository {
        var detailsCalled = 0

        /** Overrides the cached read (the LIBROFM router-merge tests: the
         *  cached listing differs from the fresh one). */
        var cachedOverride: BookDetails? = null

        override suspend fun search(query: SearchQuery): org.readaloud.app.domain.model.SourcePage =
            org.readaloud.app.domain.model.SourcePage(books = emptyList())

        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails {
            detailsCalled++
            throwOnDetails?.let { throw it }
            return details ?: throw IllegalStateException("no details configured")
        }

        override suspend fun getNewReleases(
            source: BookSource,
            page: Int,
            languageOverride: List<String>?,
        ): org.readaloud.app.domain.model.SourcePage = org.readaloud.app.domain.model.SourcePage(books = emptyList())

        override fun getBookmarks(): Flow<List<Book>> = flowOf(emptyList())

        override suspend fun setBookmarked(book: Book, bookmarked: Boolean) = Unit

        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? =
            details?.book

        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? = cachedOverride ?: details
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
        StubRepository(throwOnDetails = RuntimeException("unused")),
        StubRepository(throwOnDetails = RuntimeException("unused")),
        StubRepository(throwOnDetails = RuntimeException("unused")),
        monitor,
        StubRepository(throwOnDetails = RuntimeException("unused")),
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

    private fun downloaded(id: String, position: Int) = Chapter(
        id, "b1", BookSource.KNIGAVUHE, position, "Chapter $position",
        "https://dead.example.test/$position.mp3", localPath = "/downloads/$id.mp3",
    )

    @Test
    fun onlineSuccessWithoutChaptersIgnoresNotDownloadedCache() = runTest {
        // Second re-check finding 1: the empty-success fallback keeps only
        // DOWNLOADED cached chapters. The not-downloaded rows of a
        // no-longer-playable page carry dead URLs - they would queue, fail,
        // rebuild from the same cache and pause, looping forever. With
        // nothing downloaded, the online empty result stands.
        val cached = BookDetails(
            book = book(),
            chapters = listOf(
                Chapter("k-ch1", "b1", BookSource.KNIGAVUHE, 1, "Chapter 1", "https://example.test/1.mp3"),
                Chapter("k-ch2", "b1", BookSource.KNIGAVUHE, 2, "Chapter 2", "https://example.test/2.mp3"),
                Chapter("k-ch3", "b1", BookSource.KNIGAVUHE, 3, "Chapter 3", "https://example.test/3.mp3"),
            ),
        )
        val knigavuhe = StubRepository(details = BookDetails(book = book(), chapters = emptyList()))
        val router = BookRepositoryRouter(
            // The LIBRIVOX slot serves the cached read (shared tables).
            StubRepository(details = cached),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            knigavuhe,
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            FakeNetworkMonitor(online = true),
            StubRepository(throwOnDetails = RuntimeException("unused")),
        )

        val details = router.getBookDetails("b1", BookSource.KNIGAVUHE)

        assertTrue(
            "dead-URL cached rows must not queue",
            details.chapters.isEmpty(),
        )
        assertFalse(details.fromCache)
    }

    @Test
    fun onlineSuccessWithoutChaptersKeepsDownloadedChapters() = runTest {
        // Mixed cache: only the DOWNLOADED chapters are playable - the queue
        // is those, flagged as a cached read (gap b, narrowed).
        val cached = BookDetails(
            book = book(),
            chapters = listOf(
                downloaded("k-ch1", 1),
                Chapter("k-ch2", "b1", BookSource.KNIGAVUHE, 2, "Chapter 2", "https://example.test/2.mp3"),
                downloaded("k-ch3", 3),
            ),
        )
        val knigavuhe = StubRepository(details = BookDetails(book = book(), chapters = emptyList()))
        val router = BookRepositoryRouter(
            StubRepository(details = cached),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            knigavuhe,
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            FakeNetworkMonitor(online = true),
            StubRepository(throwOnDetails = RuntimeException("unused")),
        )

        val details = router.getBookDetails("b1", BookSource.KNIGAVUHE)

        assertEquals(listOf("k-ch1", "k-ch3"), details.chapters.map { it.id })
        assertTrue("the fallback is a cached read", details.fromCache)
    }

    @Test
    fun libroFmEmptyOnlineSuccessMergesFreshTierWithDownloadedChapters() = runTest {
        // LIBROFM design 9 step 3 (plan L2.6): the cached DETAILS OBJECT is
        // never returned for an online success - the fresh tier (owned=false
        // here, the owned->unowned transition) stands while the downloaded
        // chapters stay playable (durable offline ownership, decision 2.5).
        val fresh = BookDetails(
            book = book("b1"),
            chapters = emptyList(),
            owned = false,
            forSale = true,
        )
        val cached = BookDetails(
            book = book("b1"),
            chapters = listOf(
                Chapter("b1-ch1", "b1", BookSource.LIBRO_FM, 1, "Chapter 1", "", localPath = "/files/ch1.mp3"),
            ),
        )
        val libroFm = StubRepository(details = fresh.copy(chapters = emptyList())).apply {
            cachedOverride = cached
        }
        val router = BookRepositoryRouter(
            StubRepository(details = cached), // LIBRIVOX slot serves the cached read
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            libroFm,
            StubRepository(throwOnDetails = RuntimeException("unused")),
            FakeNetworkMonitor(online = true),
            StubRepository(throwOnDetails = RuntimeException("unused")),
        )

        val details = router.getBookDetails("b1", BookSource.LIBRO_FM)

        // The FRESH tier wins (owned=false, not the cached object)...
        assertEquals(false, details.owned)
        assertFalse(details.fromCache)
        // ...and the downloaded chapters are merged in (still playable).
        assertEquals(listOf("b1-ch1"), details.chapters.map { it.id })
    }

    @Test
    fun libroFmEmptyOnlineSuccessWithoutDownloadsStaysFreshEmpty() = runTest {
        val fresh = BookDetails(book = book("b1"), chapters = emptyList(), owned = false, forSale = true)
        val libroFm = StubRepository(details = fresh)
        val router = BookRepositoryRouter(
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            libroFm,
            StubRepository(throwOnDetails = RuntimeException("unused")),
            FakeNetworkMonitor(online = true),
            StubRepository(throwOnDetails = RuntimeException("unused")),
        )

        val details = router.getBookDetails("ghost", BookSource.LIBRO_FM)

        assertEquals(0, details.chapters.size)
        assertEquals(true, details.forSale)
        assertFalse(details.fromCache)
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
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            StubRepository(throwOnDetails = RuntimeException("unused")),
            FakeNetworkMonitor(online = true),
            StubRepository(throwOnDetails = RuntimeException("unused")),
        )

        val details = router.getBookDetails("ghost", BookSource.KNIGAVUHE)
        assertTrue(details.chapters.isEmpty())
        assertFalse(details.fromCache)
    }
    @Test
    fun youtubeRoutesToYoutubeDelegate() = runTest {
        val book = Book("ytv_u1LVuksdknk", BookSource.YOUTUBE, "YT book", "Channel")
        val details = BookDetails(book = book, chapters = listOf(
            Chapter("ytv_u1LVuksdknk:0", book.id, BookSource.YOUTUBE, 1, "Full", "https://www.youtube.com/readaloud-link/u1LVuksdknk/140", 1000),
        ))
        val ytStub = StubRepository(details = details)
        val unused = StubRepository(throwOnDetails = RuntimeException("unused"))
        val r = BookRepositoryRouter(unused, unused, unused, unused, unused, unused, unused, unused, FakeNetworkMonitor(online = true), ytStub)
        assertEquals(details, r.getBookDetails(book.id, BookSource.YOUTUBE))
    }
}
