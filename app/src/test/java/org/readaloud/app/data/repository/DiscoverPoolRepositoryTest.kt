// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.ExternalChartsLoader
import org.readaloud.app.util.DiscoveryClock

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverPoolRepositoryTest {

    private class FakeChartsLoader : ExternalChartsLoader {
        val nativeCalls = AtomicInteger()
        val ratingsCalls = AtomicInteger()
        val nativeRequests = mutableListOf<String>()
        val ratingsRequests = mutableListOf<Pair<ExternalProviderId, String>>()
        var nativeGate: CompletableDeferred<Unit>? = null
        var ratingsGate: CompletableDeferred<Unit>? = null
        var nativeError: Throwable? = null
        var ratingsError: Throwable? = null
        var nativeResult: List<PopularRanking.Ranked.ChartRanked> = emptyList()
        var ratingsResult: List<ExternalListing> = emptyList()
        val nativeByMarket = mutableMapOf<String, List<PopularRanking.Ranked.ChartRanked>>()
        val ratingsByMarket = mutableMapOf<String, List<ExternalListing>>()

        override suspend fun load(storefront: String): List<PopularRanking.Ranked.ChartRanked> =
            loadNative(storefront)

        override suspend fun loadNative(storefront: String): List<PopularRanking.Ranked.ChartRanked> {
            nativeCalls.incrementAndGet()
            nativeRequests += storefront
            nativeGate?.await()
            nativeError?.let { throw it }
            return nativeByMarket[storefront] ?: nativeResult
        }

        // Thread-safe: audibleGenreTopRated fans out on Dispatchers.Default (parallel threads);
        // an unsynchronized mutableListOf loses concurrent += writes under load.
        val genreTopRatedCalls = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
        val genreTopRatedByGenre = mutableMapOf<String, List<PopularRanking.Ranked.ChartRanked>>()

        override suspend fun loadGenreTopRated(genreId: String, storefront: String): List<PopularRanking.Ranked.ChartRanked> {
            genreTopRatedCalls += genreId to storefront
            return genreTopRatedByGenre[genreId] ?: nativeResult
        }

        override suspend fun loadRatings(
            provider: ExternalProviderId,
            storefront: String,
        ): List<ExternalListing> {
            ratingsCalls.incrementAndGet()
            ratingsRequests += provider to storefront
            ratingsGate?.await()
            ratingsError?.let { throw it }
            return ratingsByMarket[storefront] ?: ratingsResult
        }
    }

    private class FakeBookRepo : BookRepository {
        val popularCalls = AtomicInteger()
        val popularRequests = mutableListOf<Pair<BookSource, Int>>()
        var popularGate: CompletableDeferred<Unit>? = null
        var popularError: Throwable? = null
        var popularResult = SourcePage(books = emptyList())

        override suspend fun getPopularFreeFeed(source: BookSource, page: Int): SourcePage {
            popularCalls.incrementAndGet()
            popularRequests += source to page
            popularGate?.await()
            popularError?.let { throw it }
            require(source == BookSource.LITRES)
            return popularResult
        }

        override suspend fun search(query: SearchQuery): SourcePage = TODO()
        override suspend fun getNewReleases(
            source: BookSource,
            page: Int,
            languageOverride: List<String>?,
        ): SourcePage = TODO()

        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails = TODO()
        override fun getBookmarks(): Flow<List<Book>> = TODO()
        override suspend fun setBookmarked(book: Book, bookmarked: Boolean) = TODO()
        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? = TODO()
        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? = TODO()
    }

    private fun listing(
        id: String,
        provider: ExternalProviderId = ExternalProviderId.APPLE_BOOKS,
        market: String = "US",
    ) = ExternalListing(
        provider = provider,
        storefront = market,
        listingId = id,
        title = "Title $id",
        author = "Author $id",
        narrator = null,
        coverUrl = "https://example.com/$id.jpg",
        detailUrl = "https://example.com/$id",
        price = null,
        currency = null,
        rating = AttributedRating(provider.displayName, 4.5, 5.0, 100, RatingScope.RECORDING),
        language = null,
    )

    private fun chartRow(id: String, market: String = "US") = PopularRanking.Ranked.ChartRanked(
        listing = listing(id, ExternalProviderId.AUDIBLE, market),
        measure = PopularRanking.Measure.AUDIBLE_BESTSELLERS,
        feedPosition = 0,
    )

    private fun litresBook(id: String) = Book(
        id = id,
        source = BookSource.LITRES,
        title = "Book $id",
        author = "Author $id",
    )

    private fun repository(
        charts: FakeChartsLoader,
        books: FakeBookRepo = FakeBookRepo(),
        clock: DiscoveryClock = DiscoveryClock { 1_000_000L },
    ) = DiscoverPoolRepository(charts, books, clock)

    private suspend fun <T> TestScope.assertSingleFlight(
        gate: CompletableDeferred<Unit>,
        calls: AtomicInteger,
        expected: T,
        fetch: suspend () -> T,
    ) {
        val requests = List(10) { async { fetch() } }
        runCurrent()
        assertEquals(1, calls.get())

        gate.complete(Unit)
        advanceUntilIdle()

        val results = requests.awaitAll()
        assertTrue(results.all { it == expected })
        assertEquals(1, calls.get())
    }

    @Test
    fun audibleNativeCoalescesTenConcurrentCallers() = runTest(StandardTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        val expected = listOf(chartRow("a1"))
        val charts = FakeChartsLoader().apply {
            nativeResult = expected
            nativeGate = gate
        }
        val pools = repository(charts)

        assertSingleFlight(gate, charts.nativeCalls, expected) { pools.audibleNative("US") }
        assertEquals(listOf("US"), charts.nativeRequests)
    }

    @Test
    fun appleRatingsCoalescesTenConcurrentCallers() = runTest(StandardTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        val expected = listOf(listing("ap1"))
        val charts = FakeChartsLoader().apply {
            ratingsResult = expected
            ratingsGate = gate
        }
        val pools = repository(charts)

        assertSingleFlight(gate, charts.ratingsCalls, expected) { pools.appleRatings("US") }
        assertEquals(listOf(ExternalProviderId.APPLE_BOOKS to "US"), charts.ratingsRequests)
    }

    @Test
    fun litresPopularFreeCoalescesTenConcurrentCallers() = runTest(StandardTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        val expected = SourcePage(books = listOf(litresBook("l1")), nextCursor = "next")
        val books = FakeBookRepo().apply {
            popularResult = expected
            popularGate = gate
        }
        val pools = repository(FakeChartsLoader(), books)

        assertSingleFlight(gate, books.popularCalls, expected) { pools.litresPopularFree() }
        assertEquals(listOf(BookSource.LITRES to 0), books.popularRequests)
    }

    @Test
    fun nonEmptyPoolsRemainCachedUntilThirtyMinuteBoundary() = runTest(StandardTestDispatcher()) {
        var now = 5_000L
        val charts = FakeChartsLoader()
        val books = FakeBookRepo()
        val pools = repository(charts, books, DiscoveryClock { now })
        val audible = listOf(chartRow("a1"))
        val apple = listOf(listing("ap1"))
        val litres = SourcePage(books = listOf(litresBook("l1")))
        charts.nativeResult = audible
        charts.ratingsResult = apple
        books.popularResult = litres

        assertEquals(audible, pools.audibleNative("US"))
        assertEquals(apple, pools.appleRatings("US"))
        assertEquals(litres, pools.litresPopularFree())

        charts.nativeResult = listOf(chartRow("a2"))
        charts.ratingsResult = listOf(listing("ap2"))
        books.popularResult = SourcePage(books = listOf(litresBook("l2")))
        now += 30 * 60 * 1000L - 1
        assertEquals(audible, pools.audibleNative("US"))
        assertEquals(apple, pools.appleRatings("US"))
        assertEquals(litres, pools.litresPopularFree())
        assertEquals(1, charts.nativeCalls.get())
        assertEquals(1, charts.ratingsCalls.get())
        assertEquals(1, books.popularCalls.get())

        now += 1
        assertEquals(listOf("a2"), pools.audibleNative("US").map { it.listing.listingId })
        assertEquals(listOf("ap2"), pools.appleRatings("US").map { it.listingId })
        assertEquals(listOf("l2"), pools.litresPopularFree().books.map { it.id })
        assertEquals(2, charts.nativeCalls.get())
        assertEquals(2, charts.ratingsCalls.get())
        assertEquals(2, books.popularCalls.get())
    }

    @Test
    fun forceRefreshRefetchesAndReplacesEveryWarmPool() = runTest(StandardTestDispatcher()) {
        val charts = FakeChartsLoader()
        val books = FakeBookRepo()
        val pools = repository(charts, books)
        charts.nativeResult = listOf(chartRow("a1"))
        charts.ratingsResult = listOf(listing("ap1"))
        books.popularResult = SourcePage(books = listOf(litresBook("l1")))
        pools.audibleNative("US")
        pools.appleRatings("US")
        pools.litresPopularFree()

        val audible = listOf(chartRow("a2"))
        val apple = listOf(listing("ap2"))
        val litres = SourcePage(books = listOf(litresBook("l2")))
        charts.nativeResult = audible
        charts.ratingsResult = apple
        books.popularResult = litres
        assertEquals(audible, pools.audibleNative("US", forceRefresh = true))
        assertEquals(apple, pools.appleRatings("US", forceRefresh = true))
        assertEquals(litres, pools.litresPopularFree(forceRefresh = true))
        assertEquals(2, charts.nativeCalls.get())
        assertEquals(2, charts.ratingsCalls.get())
        assertEquals(2, books.popularCalls.get())

        assertEquals(audible, pools.audibleNative("US"))
        assertEquals(apple, pools.appleRatings("US"))
        assertEquals(litres, pools.litresPopularFree())
        assertEquals(2, charts.nativeCalls.get())
        assertEquals(2, charts.ratingsCalls.get())
        assertEquals(2, books.popularCalls.get())
    }

    @Test
    fun emptySuccessfulResultsAreNotCached() = runTest(StandardTestDispatcher()) {
        val charts = FakeChartsLoader()
        val books = FakeBookRepo()
        val pools = repository(charts, books)

        assertTrue(pools.audibleNative("US").isEmpty())
        assertTrue(pools.appleRatings("US").isEmpty())
        assertTrue(pools.litresPopularFree().books.isEmpty())
        pools.audibleNative("US")
        pools.appleRatings("US")
        pools.litresPopularFree()
        assertEquals(2, charts.nativeCalls.get())
        assertEquals(2, charts.ratingsCalls.get())
        assertEquals(2, books.popularCalls.get())

        val audible = listOf(chartRow("a1"))
        val apple = listOf(listing("ap1"))
        val litres = SourcePage(books = listOf(litresBook("l1")))
        charts.nativeResult = audible
        charts.ratingsResult = apple
        books.popularResult = litres
        assertEquals(audible, pools.audibleNative("US"))
        assertEquals(apple, pools.appleRatings("US"))
        assertEquals(litres, pools.litresPopularFree())
        assertEquals(audible, pools.audibleNative("US"))
        assertEquals(apple, pools.appleRatings("US"))
        assertEquals(litres, pools.litresPopularFree())
        assertEquals(3, charts.nativeCalls.get())
        assertEquals(3, charts.ratingsCalls.get())
        assertEquals(3, books.popularCalls.get())
    }

    @Test
    fun failuresPropagateAndAreNotCached() = runTest(StandardTestDispatcher()) {
        val charts = FakeChartsLoader()
        val books = FakeBookRepo()
        val pools = repository(charts, books)
        val audible = listOf(chartRow("a1"))
        val apple = listOf(listing("ap1"))
        val litres = SourcePage(books = listOf(litresBook("l1")))
        charts.nativeResult = audible
        charts.ratingsResult = apple
        books.popularResult = litres

        val nativeFailure = IOException("native")
        charts.nativeError = nativeFailure
        assertSame(nativeFailure, runCatching { pools.audibleNative("US") }.exceptionOrNull())
        charts.nativeError = null
        assertEquals(audible, pools.audibleNative("US"))
        assertEquals(audible, pools.audibleNative("US"))
        assertEquals(2, charts.nativeCalls.get())

        val ratingsFailure = IOException("ratings")
        charts.ratingsError = ratingsFailure
        assertSame(ratingsFailure, runCatching { pools.appleRatings("US") }.exceptionOrNull())
        charts.ratingsError = null
        assertEquals(apple, pools.appleRatings("US"))
        assertEquals(apple, pools.appleRatings("US"))
        assertEquals(2, charts.ratingsCalls.get())

        val popularFailure = IOException("popular")
        books.popularError = popularFailure
        assertSame(popularFailure, runCatching { pools.litresPopularFree() }.exceptionOrNull())
        books.popularError = null
        assertEquals(litres, pools.litresPopularFree())
        assertEquals(litres, pools.litresPopularFree())
        assertEquals(2, books.popularCalls.get())
    }

    @Test
    fun differentMarketKeysFetchConcurrentlyAndCacheIndependently() = runTest(StandardTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        val us = listOf(chartRow("us", "US"))
        val gb = listOf(chartRow("gb", "GB"))
        val charts = FakeChartsLoader().apply {
            nativeGate = gate
            nativeByMarket["US"] = us
            nativeByMarket["GB"] = gb
        }
        val pools = repository(charts)

        val usRequest = async { pools.audibleNative("US") }
        val gbRequest = async { pools.audibleNative("GB") }
        runCurrent()
        assertEquals(2, charts.nativeCalls.get())
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(us, usRequest.await())
        assertEquals(gb, gbRequest.await())
        assertEquals(us, pools.audibleNative("US"))
        assertEquals(gb, pools.audibleNative("GB"))
        assertEquals(2, charts.nativeCalls.get())
    }

    @Test
    fun unsupportedAndLowercaseMarketsUseNormalizedUsGbCacheKeys() = runTest(StandardTestDispatcher()) {
        val charts = FakeChartsLoader().apply {
            nativeResult = listOf(chartRow("a1"))
            ratingsResult = listOf(listing("ap1"))
        }
        val pools = repository(charts)

        pools.audibleNative("AUTO")
        pools.audibleNative("RU")
        pools.audibleNative("gb")
        pools.appleRatings("AUTO")
        pools.appleRatings("RU")
        pools.appleRatings("gB")

        assertEquals(listOf("US", "GB"), charts.nativeRequests)
        assertEquals(
            listOf(
                ExternalProviderId.APPLE_BOOKS to "US",
                ExternalProviderId.APPLE_BOOKS to "GB",
            ),
            charts.ratingsRequests,
        )
    }

    @Test
    fun cancellingWaitingFollowerLeavesFetchAndCacheUsable() = runTest(StandardTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        val expected = listOf(chartRow("a1"))
        val charts = FakeChartsLoader().apply {
            nativeResult = expected
            nativeGate = gate
        }
        val pools = repository(charts)
        val first = async { pools.audibleNative("US") }
        val follower = async { pools.audibleNative("US") }
        runCurrent()

        follower.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(expected, first.await())
        assertTrue(follower.isCancelled)
        assertEquals(1, charts.nativeCalls.get())
        assertEquals(expected, pools.audibleNative("US"))
        assertEquals(1, charts.nativeCalls.get())
    }

    @Test
    fun invalidateAllForcesFreshReadsFromAllPools() = runTest(StandardTestDispatcher()) {
        val charts = FakeChartsLoader().apply { nativeResult = listOf(chartRow("a1")) }
        val pools = repository(charts)
        pools.audibleNative("US")
        assertEquals(1, charts.nativeCalls.get())
        assertEquals(1, charts.nativeCalls.get())

        pools.invalidateAll()
        charts.nativeResult = listOf(chartRow("a2"))
        assertEquals(listOf(chartRow("a2")), pools.audibleNative("US"))
        assertEquals(2, charts.nativeCalls.get())
    }

    @Test
    fun audibleGenreTopRatedCombinesSelectedGenresAndCachesWithinTtl() = runTest(StandardTestDispatcher()) {
        val charts = FakeChartsLoader()
        val a = chartRow("sf1")
        val b = chartRow("sf2")
        val dup = chartRow("sf1")
        charts.genreTopRatedByGenre["fantasy_scifi"] = listOf(a, b)
        charts.genreTopRatedByGenre["humor"] = listOf(dup, chartRow("com1"))
        val pools = repository(charts)

        val first = pools.audibleGenreTopRated(listOf("fantasy_scifi", "humor"), "US")
        assertEquals(listOf("sf1", "sf2", "com1"), first.map { it.listing.listingId })
        assertTrue(first.all { it.measure == PopularRanking.Measure.AUDIBLE_TOP_RATED })
        val again = pools.audibleGenreTopRated(listOf("humor", "fantasy_scifi"), "US")
        assertEquals(first, again)
        assertEquals(2, charts.genreTopRatedCalls.size)
    }
}
