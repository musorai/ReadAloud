// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.DiscoverPoolRepository
import org.readaloud.app.domain.model.AppSettings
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
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.TestSettingsRepository
import org.readaloud.app.util.DiscoveryClock

@OptIn(ExperimentalCoroutinesApi::class)
class SourceChartsViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeChartsLoader : ExternalChartsLoader {
        var nativeByMarket: MutableMap<String, List<PopularRanking.Ranked.ChartRanked>> = mutableMapOf()
        var ratingsResult: List<ExternalListing> = emptyList()
        var ratingsError: Throwable? = null
        var nativeGate: CompletableDeferred<Unit>? = null
        val nativeCalls = mutableListOf<String>()
        val ratingsCalls = mutableListOf<Pair<ExternalProviderId, String>>()

        override suspend fun load(storefront: String): List<PopularRanking.Ranked.ChartRanked> =
            loadNative(storefront)

        override suspend fun loadNative(storefront: String): List<PopularRanking.Ranked.ChartRanked> {
            nativeCalls += storefront
            nativeGate?.await()
            return nativeByMarket[storefront].orEmpty()
        }

        var genreTopRatedResult: List<PopularRanking.Ranked.ChartRanked> = emptyList()
        override suspend fun loadGenreTopRated(genreId: String, storefront: String): List<PopularRanking.Ranked.ChartRanked> = genreTopRatedResult

        override suspend fun loadRatings(provider: ExternalProviderId, storefront: String): List<ExternalListing> {
            ratingsCalls += provider to storefront
            ratingsError?.let { throw it }
            return ratingsResult
        }
    }

    private class FakeBookRepo : BookRepository {
        var popularBooks: List<Book> = emptyList()
        var popularError: Throwable? = null
        val popularCalls = mutableListOf<Pair<BookSource, Int>>()

        override suspend fun getPopularFreeFeed(source: BookSource, page: Int): SourcePage {
            popularCalls += source to page
            popularError?.let { throw it }
            require(source == BookSource.LITRES)
            return SourcePage(books = popularBooks)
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
        score: Double? = null,
        votes: Int? = null,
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
        rating = score?.let {
            AttributedRating(provider.displayName, it, 5.0, votes, RatingScope.RECORDING)
        },
        language = null,
    )

    private fun chartRow(
        id: String,
        measure: PopularRanking.Measure,
        position: Int,
        market: String = "US",
        score: Double? = if (measure == PopularRanking.Measure.AUDIBLE_TOP_RATED) 4.8 else null,
        votes: Int? = if (measure == PopularRanking.Measure.AUDIBLE_TOP_RATED) 100 else null,
        genres: List<String> = emptyList(),
    ) = PopularRanking.Ranked.ChartRanked(
        listing = listing(id, ExternalProviderId.AUDIBLE, market, score, votes).copy(genres = genres),
        measure = measure,
        feedPosition = position,
    )

    private fun litresBook(id: String, score: Double? = null, votes: Int? = null) = Book(
        id = id,
        source = BookSource.LITRES,
        title = "Book $id",
        author = "Author $id",
        rating = score,
        ratingCount = votes,
    )

    private fun vm(
        charts: FakeChartsLoader,
        books: FakeBookRepo = FakeBookRepo(),
        settings: TestSettingsRepository = TestSettingsRepository(AppSettings(discoveryStorefront = "US")),
        store: DiscoveryProfileStore = DiscoveryProfileStore(InMemoryPreferencesDataStore()),
    ) = SourceChartsViewModel(
        DiscoverPoolRepository(charts, books, DiscoveryClock { 1_000_000L }),
        settings,
        store,
    )

    @Test
    fun defaultAudibleLoadsOnceAndMeasureToggleUsesCache() = runTest {
        val charts = FakeChartsLoader().apply {
            nativeByMarket["US"] = listOf(
                chartRow("a1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0),
                chartRow("t1", PopularRanking.Measure.AUDIBLE_TOP_RATED, 1),
                chartRow("a2", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 2),
                chartRow("t2", PopularRanking.Measure.AUDIBLE_TOP_RATED, 3),
            )
        }
        val repo = FakeBookRepo()
        val viewModel = vm(charts, repo)
        advanceUntilIdle()

        val initial = viewModel.uiState.value
        assertEquals(listOf(ShelfSource.AUDIBLE, ShelfSource.APPLE), initial.availableSources)
        assertEquals(ShelfSource.AUDIBLE, initial.selectedSource)
        assertEquals(ShelfMeasure.TOP_RATED, initial.measure)
        assertFalse(initial.loading)
        assertFalse(initial.error)
        assertEquals(listOf("t1", "t2"), initial.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertTrue(initial.items.all { (it as SourceShelfItem.External).detailRank == null })
        assertTrue(initial.items.all { it is SourceShelfItem.External && it.detailMeasure == "AUDIBLE_TOP_RATED" })
        assertEquals(R.string.popular_measure_audible_top, initial.metricLabelRes)
        assertEquals(R.string.source_sub_audible_top, initial.orderNoteRes)
        assertEquals(PopularRanking.MIN_VOTES, initial.orderNoteArg)

        viewModel.selectMeasure(ShelfMeasure.POPULAR)
        advanceUntilIdle()
        val pop = viewModel.uiState.value
        assertEquals(ShelfMeasure.POPULAR, pop.measure)
        assertEquals(listOf("a1", "a2"), pop.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals(listOf(1, 3), pop.items.map { (it as SourceShelfItem.External).detailRank })
        assertTrue(pop.items.all { it is SourceShelfItem.External && it.detailMeasure == "AUDIBLE_BESTSELLERS" })
        assertEquals(R.string.popular_measure_audible_best, pop.metricLabelRes)
        assertEquals(R.string.source_sub_audible_pop, pop.orderNoteRes)
        assertNull(pop.orderNoteArg)

        viewModel.selectMeasure(ShelfMeasure.TOP_RATED)
        advanceUntilIdle()
        val top = viewModel.uiState.value
        assertEquals(ShelfMeasure.TOP_RATED, top.measure)
        assertEquals(listOf("t1", "t2"), top.items.map { (it as SourceShelfItem.External).listing.listingId })

        viewModel.selectMeasure(ShelfMeasure.POPULAR)
        advanceUntilIdle()
        assertEquals(listOf("a1", "a2"), viewModel.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals(listOf("US"), charts.nativeCalls)
        assertTrue(charts.ratingsCalls.isEmpty())
        assertTrue(repo.popularCalls.isEmpty())
    }

    @Test
    fun audibleTopRatedFiltersToSelectedInterestsAndSortsByRatingIncludingGenrePool() = runTest {
        val charts = FakeChartsLoader().apply {
            nativeByMarket["US"] = listOf(
                chartRow("comedy", PopularRanking.Measure.AUDIBLE_TOP_RATED, 0, score = 4.95, votes = 9_000, genres = listOf("Comedy & Humor")),
                chartRow("sf-low", PopularRanking.Measure.AUDIBLE_TOP_RATED, 1, score = 4.6, votes = 2_000, genres = listOf("Science Fiction")),
            )
            genreTopRatedResult = listOf(
                chartRow("sf-high", PopularRanking.Measure.AUDIBLE_TOP_RATED, 0, score = 4.9, votes = 5_000, genres = listOf("Science Fiction & Fantasy")),
            )
        }
        val settings = TestSettingsRepository(AppSettings(discoveryStorefront = "US", discoveryInterestGenreIds = listOf("fantasy_scifi")))
        val viewModel = vm(charts, settings = settings)
        // DiscoverPoolRepository.audibleGenreTopRated fans out on real
        // Dispatchers.Default threads; virtual-time advanceUntilIdle() alone
        // returns once test-scheduler tasks drain, before those background
        // threads finish. Bounded real-time poll with yields advances the
        // test scheduler between checks; exact assertions below still fail
        // on timeout if the pool never lands.
        val expectedIds = listOf("sf-high", "sf-low")
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline &&
            viewModel.uiState.value.items.map { (it as? SourceShelfItem.External)?.listing?.listingId } != expectedIds
        ) {
            advanceUntilIdle()
            Thread.sleep(10)
            kotlinx.coroutines.yield()
        }
        advanceUntilIdle()
        assertEquals(ShelfMeasure.TOP_RATED, viewModel.uiState.value.measure)
        assertEquals(
            expectedIds,
            viewModel.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId },
        )
    }

    @Test
    fun measureToggleWhileInitialLoadInFlightProjectsLatestMeasure() = runTest {
        val charts = FakeChartsLoader().apply {
            nativeByMarket["US"] = listOf(
                chartRow("a1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0),
                chartRow("t1", PopularRanking.Measure.AUDIBLE_TOP_RATED, 1),
            )
        }
        val viewModel = vm(charts)
        // Before scheduler runs, initial load is still pending.
        viewModel.selectMeasure(ShelfMeasure.TOP_RATED)
        advanceUntilIdle()
        assertEquals(listOf("t1"), viewModel.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals(1, charts.nativeCalls.size)
    }

    @Test
    fun disablingAudibleSwitchesToAppleAndReEnablingRestoresAvailability() = runTest {
        val charts = FakeChartsLoader().apply {
            nativeByMarket["US"] = listOf(chartRow("a1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0))
            ratingsResult = listOf(listing("ap1"), listing("ap2"))
        }
        val store = DiscoveryProfileStore(InMemoryPreferencesDataStore())
        val viewModel = vm(charts, store = store)
        advanceUntilIdle()
        assertEquals(ShelfSource.AUDIBLE, viewModel.uiState.value.selectedSource)
        viewModel.selectMeasure(ShelfMeasure.POPULAR)

        store.setChartsEnabled(false)
        advanceUntilIdle()
        val disabled = viewModel.uiState.value
        assertEquals(listOf(ShelfSource.APPLE), disabled.availableSources)
        assertEquals(ShelfSource.APPLE, disabled.selectedSource)
        assertFalse(disabled.loading)
        assertEquals(listOf("ap1", "ap2"), disabled.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals(listOf(ExternalProviderId.APPLE_BOOKS to "US"), charts.ratingsCalls)

        // Selecting unavailable Audible is ignored.
        viewModel.selectSource(ShelfSource.AUDIBLE)
        advanceUntilIdle()
        assertEquals(ShelfSource.APPLE, viewModel.uiState.value.selectedSource)
        assertEquals(1, charts.nativeCalls.size)

        store.setChartsEnabled(true)
        advanceUntilIdle()
        assertEquals(listOf(ShelfSource.AUDIBLE, ShelfSource.APPLE), viewModel.uiState.value.availableSources)
        // Remains on APPLE (still available), cached raw pool so no extra loadRatings.
        assertEquals(ShelfSource.APPLE, viewModel.uiState.value.selectedSource)
        assertEquals(1, charts.ratingsCalls.size)
    }

    @Test
    fun applePopularKeepsChartOrderAndTopRatedAppliesShrinkageFromCache() = runTest {
        val charts = FakeChartsLoader().apply {
            nativeByMarket["US"] = listOf(chartRow("a1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0))
            ratingsResult = listOf(
                listing("fiveLowVotes", score = 5.0, votes = 20),   // index 0
                listing("tooFew", score = 4.9, votes = 19),          // filtered out
                listing("highVolume", score = 4.8, votes = 5000),    // index 2
                listing("mid", score = 4.6, votes = 100),             // index 3
            )
        }
        val viewModel = vm(charts)
        advanceUntilIdle()
        viewModel.selectSource(ShelfSource.APPLE)
        viewModel.selectMeasure(ShelfMeasure.POPULAR)
        advanceUntilIdle()

        val popular = viewModel.uiState.value
        assertEquals(
            listOf("fiveLowVotes", "tooFew", "highVolume", "mid"),
            popular.items.map { (it as SourceShelfItem.External).listing.listingId },
        )
        assertEquals(listOf(1, 2, 3, 4), popular.items.map { (it as SourceShelfItem.External).detailRank })
        assertTrue(popular.items.all { it is SourceShelfItem.External && it.detailMeasure == "RATING" })
        assertEquals(R.string.source_chart_order, popular.metricLabelRes)
        assertEquals(R.string.source_sub_apple_pop, popular.orderNoteRes)
        assertNull(popular.orderNoteArg)

        viewModel.selectMeasure(ShelfMeasure.TOP_RATED)
        advanceUntilIdle()
        val top = viewModel.uiState.value
        // Shrunk: 4.8/5000 -> 4.7988, 5.0/20 -> 4.7222, 4.6/100 -> 4.58.
        assertEquals(
            listOf("highVolume", "fiveLowVotes", "mid"),
            top.items.map { (it as SourceShelfItem.External).listing.listingId },
        )
        assertTrue(top.items.all { it is SourceShelfItem.External && it.detailRank == null && it.detailMeasure == "RATING" })
        assertEquals(R.string.source_top_rated_in_chart, top.metricLabelRes)
        assertEquals(R.string.source_sub_apple_top, top.orderNoteRes)
        assertEquals(PopularRanking.MIN_VOTES, top.orderNoteArg)

        viewModel.selectMeasure(ShelfMeasure.POPULAR)
        viewModel.selectMeasure(ShelfMeasure.TOP_RATED)
        advanceUntilIdle()
        assertEquals(1, charts.ratingsCalls.size)
    }

    @Test
    fun litresGatedOnOptInAndUsesFeedOnlyOnceAcrossMeasureAndMarket() = runTest {
        val charts = FakeChartsLoader()
        val repo = FakeBookRepo().apply {
            popularBooks = listOf(
                litresBook("zeta", 5.0, 20),
                litresBook("alpha", 4.8, 5000),
                litresBook("lowVotes", 4.99, 5),
                litresBook("unrated"),
            )
        }
        val settings = TestSettingsRepository(AppSettings(discoveryStorefront = "US"))
        val viewModel = vm(charts, repo, settings)
        advanceUntilIdle()
        assertFalse(ShelfSource.LITRES in viewModel.uiState.value.availableSources)

        settings.setSourceEnabled(BookSource.LITRES.name, true)
        advanceUntilIdle()
        assertEquals(listOf(ShelfSource.AUDIBLE, ShelfSource.APPLE, ShelfSource.LITRES), viewModel.uiState.value.availableSources)
        // Still on AUDIBLE: no Litres fetch until selected.
        assertTrue(repo.popularCalls.isEmpty())

        viewModel.selectSource(ShelfSource.LITRES)
        viewModel.selectMeasure(ShelfMeasure.POPULAR)
        advanceUntilIdle()
        val popular = viewModel.uiState.value
        assertEquals(ShelfSource.LITRES, popular.selectedSource)
        assertEquals(listOf("zeta", "alpha", "lowVotes", "unrated"), popular.items.map { (it as SourceShelfItem.Connected).book.id })
        assertTrue(popular.items.all { it is SourceShelfItem.Connected })
        assertEquals(R.string.popular_measure_litres, popular.metricLabelRes)
        assertEquals(R.string.source_sub_litres_pop, popular.orderNoteRes)
        assertNull(popular.orderNoteArg)
        assertEquals(listOf(BookSource.LITRES to 0), repo.popularCalls)
        assertTrue(charts.ratingsCalls.isEmpty())

        viewModel.selectMeasure(ShelfMeasure.TOP_RATED)
        advanceUntilIdle()
        val top = viewModel.uiState.value
        assertEquals(listOf("alpha", "zeta"), top.items.map { (it as SourceShelfItem.Connected).book.id })
        assertEquals(R.string.source_top_rated_in_feed, top.metricLabelRes)
        assertEquals(R.string.source_sub_litres_top, top.orderNoteRes)
        assertEquals(PopularRanking.MIN_VOTES, top.orderNoteArg)

        // Market change while on Litres keeps cache and does not refetch Litres.
        viewModel.selectMarket("GB")
        advanceUntilIdle()
        assertEquals("GB", viewModel.uiState.value.market)
        assertEquals(1, repo.popularCalls.size)
        assertEquals(listOf("alpha", "zeta"), viewModel.uiState.value.items.map { (it as SourceShelfItem.Connected).book.id })

        // Disabling LITRES removes it, switches away and never queries Litres again.
        settings.setSourceEnabled(BookSource.LITRES.name, false)
        advanceUntilIdle()
        val afterDisable = viewModel.uiState.value
        assertFalse(ShelfSource.LITRES in afterDisable.availableSources)
        assertTrue(afterDisable.selectedSource != ShelfSource.LITRES)
        assertEquals(ShelfSource.AUDIBLE, afterDisable.selectedSource)
        viewModel.selectSource(ShelfSource.LITRES)
        advanceUntilIdle()
        assertEquals(1, repo.popularCalls.size)
        assertEquals(listOf("US", "GB"), charts.nativeCalls)
        assertTrue(charts.ratingsCalls.isEmpty())
    }

    @Test
    fun marketSwitchReloadsExternalOnceIgnoresInvalidAndRespectsManualOverride() = runTest {
        val charts = FakeChartsLoader().apply {
            nativeByMarket["US"] = listOf(chartRow("us1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0, "US"))
            nativeByMarket["GB"] = listOf(chartRow("gb1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0, "GB"))
        }
        val settings = TestSettingsRepository(AppSettings(discoveryStorefront = "US"))
        val viewModel = vm(charts, settings = settings)
        advanceUntilIdle()
        viewModel.selectMeasure(ShelfMeasure.POPULAR)
        assertEquals("US", viewModel.uiState.value.market)

        viewModel.selectMarket("RU")
        advanceUntilIdle()
        assertEquals("US", viewModel.uiState.value.market)
        assertFalse(viewModel.uiState.value.manualMarket)
        assertEquals(listOf("US"), charts.nativeCalls)

        viewModel.selectMarket("GB")
        advanceUntilIdle()
        val gb = viewModel.uiState.value
        assertEquals("GB", gb.market)
        assertTrue(gb.manualMarket)
        assertEquals(listOf("gb1"), gb.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals(listOf("US", "GB"), charts.nativeCalls)

        // Switching back to US hits raw pool cache (zero network) once cached.
        viewModel.selectMarket("US")
        advanceUntilIdle()
        assertEquals(listOf("us1"), viewModel.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals(listOf("US", "GB"), charts.nativeCalls)

        // Settings storefront changes no longer override manual market.
        settings.setDiscoveryStorefront("GB")
        advanceUntilIdle()
        assertEquals("US", viewModel.uiState.value.market)
    }

    @Test
    fun settingsStorefrontChangeUpdatesMarketWhenNotManual() = runTest {
        val charts = FakeChartsLoader().apply {
            nativeByMarket["US"] = listOf(chartRow("us1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0, "US"))
            nativeByMarket["GB"] = listOf(chartRow("gb1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0, "GB"))
        }
        val settings = TestSettingsRepository(AppSettings(discoveryStorefront = "US"))
        val viewModel = vm(charts, settings = settings)
        advanceUntilIdle()
        viewModel.selectMeasure(ShelfMeasure.POPULAR)

        settings.setDiscoveryStorefront("GB")
        advanceUntilIdle()
        assertEquals("GB", viewModel.uiState.value.market)
        assertFalse(viewModel.uiState.value.manualMarket)
        assertEquals(listOf("gb1"), viewModel.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId })

        // Unsupported market from settings falls back to US.
        settings.setDiscoveryStorefront("RU")
        advanceUntilIdle()
        assertEquals("US", viewModel.uiState.value.market)
    }

    @Test
    fun appleErrorSetsErrorNotCachedAndRefreshSucceeds() = runTest {
        val charts = FakeChartsLoader().apply {
            ratingsError = IllegalStateException("network down")
            ratingsResult = listOf(listing("ok"))
        }
        val viewModel = vm(charts)
        advanceUntilIdle()
        viewModel.selectMeasure(ShelfMeasure.POPULAR)
        viewModel.selectSource(ShelfSource.APPLE)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.loading)
        assertTrue(viewModel.uiState.value.items.isEmpty())

        charts.ratingsError = null
        viewModel.refresh()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.loading)
        assertEquals(1, viewModel.uiState.value.items.size)
        assertEquals(2, charts.ratingsCalls.size)
    }

    @Test
    fun litresErrorSetsErrorNotCachedAndRefreshSucceeds() = runTest {
        val settings = TestSettingsRepository(
            AppSettings(discoveryStorefront = "US", enabledSources = listOf(BookSource.LITRES.name)),
        )
        val repo = FakeBookRepo().apply { popularError = IllegalStateException("boom") }
        val charts = FakeChartsLoader()
        val viewModel = vm(charts, repo, settings)
        advanceUntilIdle()
        viewModel.selectSource(ShelfSource.LITRES)
        viewModel.selectMeasure(ShelfMeasure.POPULAR)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.loading)
        assertTrue(viewModel.uiState.value.items.isEmpty())

        repo.popularError = null
        repo.popularBooks = listOf(litresBook("l1"))
        viewModel.refresh()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.error)
        assertEquals(1, viewModel.uiState.value.items.size)
        assertEquals(2, repo.popularCalls.size)
    }

    @Test
    fun concurrentViewModelsShareOnePoolFetch() = runTest {
        val gate = CompletableDeferred<Unit>()
        val charts = FakeChartsLoader().apply {
            nativeByMarket["US"] = listOf(
                chartRow("t1", PopularRanking.Measure.AUDIBLE_TOP_RATED, 0),
            )
            nativeGate = gate
        }
        val pools = DiscoverPoolRepository(charts, FakeBookRepo(), DiscoveryClock { 1_000_000L })
        val first = SourceChartsViewModel(
            pools,
            TestSettingsRepository(AppSettings(discoveryStorefront = "US")),
            DiscoveryProfileStore(InMemoryPreferencesDataStore()),
        )
        val second = SourceChartsViewModel(
            pools,
            TestSettingsRepository(AppSettings(discoveryStorefront = "US")),
            DiscoveryProfileStore(InMemoryPreferencesDataStore()),
        )

        runCurrent()
        assertEquals(listOf("US"), charts.nativeCalls)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("t1"), first.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals(listOf("t1"), second.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals(listOf("US"), charts.nativeCalls)
    }

    @Test
    fun refreshBypassesSharedPoolsForEverySource() = runTest {
        val charts = FakeChartsLoader().apply {
            nativeByMarket["US"] = listOf(
                chartRow("a1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0),
            )
            ratingsResult = listOf(listing("ap1"))
        }
        val books = FakeBookRepo().apply { popularBooks = listOf(litresBook("l1")) }
        val settings = TestSettingsRepository(
            AppSettings(discoveryStorefront = "US", enabledSources = listOf(BookSource.LITRES.name)),
        )
        val viewModel = vm(charts, books, settings)
        viewModel.selectMeasure(ShelfMeasure.POPULAR)
        advanceUntilIdle()
        assertEquals(listOf("a1"), viewModel.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId })

        charts.nativeByMarket["US"] = listOf(
            chartRow("a2", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 0),
        )
        viewModel.refresh()
        advanceUntilIdle()
        assertEquals(listOf("a2"), viewModel.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals(2, charts.nativeCalls.size)

        viewModel.selectSource(ShelfSource.APPLE)
        advanceUntilIdle()
        assertEquals(listOf("ap1"), viewModel.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId })
        charts.ratingsResult = listOf(listing("ap2"))
        viewModel.refresh()
        advanceUntilIdle()
        assertEquals(listOf("ap2"), viewModel.uiState.value.items.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals(2, charts.ratingsCalls.size)

        viewModel.selectSource(ShelfSource.LITRES)
        advanceUntilIdle()
        assertEquals(listOf("l1"), viewModel.uiState.value.items.map { (it as SourceShelfItem.Connected).book.id })
        books.popularBooks = listOf(litresBook("l2"))
        viewModel.refresh()
        advanceUntilIdle()
        assertEquals(listOf("l2"), viewModel.uiState.value.items.map { (it as SourceShelfItem.Connected).book.id })
        assertEquals(2, books.popularCalls.size)
    }

    @Test
    fun pureProjectionAndLabelsCoverAllCombinations() {
        val best = chartRow("b1", PopularRanking.Measure.AUDIBLE_BESTSELLERS, 4)
        val top = chartRow("t1", PopularRanking.Measure.AUDIBLE_TOP_RATED, 7)
        val audiblePool = SourceChartsRawPool.Audible(listOf(best, top))
        assertEquals(
            listOf("b1"),
            projectSourceShelf(ShelfSource.AUDIBLE, ShelfMeasure.POPULAR, audiblePool)
                .map { (it as SourceShelfItem.External).listing.listingId },
        )
        assertEquals(5, (projectSourceShelf(ShelfSource.AUDIBLE, ShelfMeasure.POPULAR, audiblePool).first() as SourceShelfItem.External).detailRank)
        assertNull((projectSourceShelf(ShelfSource.AUDIBLE, ShelfMeasure.TOP_RATED, audiblePool).first() as SourceShelfItem.External).detailRank)

        val applePool = SourceChartsRawPool.Apple(
            listOf(listing("p1", score = 4.5, votes = 30), listing("p2", score = 4.8, votes = 10)),
        )
        val applePopular = projectSourceShelf(ShelfSource.APPLE, ShelfMeasure.POPULAR, applePool)
        assertEquals(2, applePopular.size)
        assertEquals(1, (applePopular[0] as SourceShelfItem.External).detailRank)
        val appleTop = projectSourceShelf(ShelfSource.APPLE, ShelfMeasure.TOP_RATED, applePool)
        assertEquals(listOf("p1"), appleTop.map { (it as SourceShelfItem.External).listing.listingId })
        assertNull((appleTop[0] as SourceShelfItem.External).detailRank)

        val litresPool = SourceChartsRawPool.Litres(listOf(litresBook("b"), litresBook("a", 4.9, 40)))
        assertEquals(listOf("b", "a"), projectSourceShelf(ShelfSource.LITRES, ShelfMeasure.POPULAR, litresPool).map { (it as SourceShelfItem.Connected).book.id })
        assertEquals(listOf("a"), projectSourceShelf(ShelfSource.LITRES, ShelfMeasure.TOP_RATED, litresPool).map { (it as SourceShelfItem.Connected).book.id })

        assertEquals("ext:APPLE_BOOKS:US:p1", (applePopular[0] as SourceShelfItem.External).key)
        assertEquals("rec:LITRES:b", (projectSourceShelf(ShelfSource.LITRES, ShelfMeasure.POPULAR, litresPool).first() as SourceShelfItem.Connected).key)

        val labels = ShelfSource.entries.flatMap { s ->
            ShelfMeasure.entries.map { m -> Triple(s, m, sourceShelfLabels(s, m)) }
        }
        assertEquals(6, labels.map { it.third }.toSet().size)
        assertTrue(labels.all { it.third.metricLabelRes != 0 && it.third.orderNoteRes != 0 })
    }

    @Test
    fun applyInitialSelectionBeforeConfigEmissionAppliesPendingSourceAndMeasure() = runTest {
        val settings = TestSettingsRepository(
            AppSettings(discoveryStorefront = "US", enabledSources = listOf(BookSource.LITRES.name)),
        )
        settings.setSourceEnabled(BookSource.LITRES.name, true)
        val charts = FakeChartsLoader()
        val repo = FakeBookRepo().apply { popularBooks = listOf(litresBook("l1", 4.8, 300)) }
        val viewModel = vm(charts, repo, settings = settings)

        // Called synchronously after construction, before the settings flow emits.
        viewModel.applyInitialSelection("litres", "TOP_RATED")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(ShelfSource.LITRES, state.selectedSource)
        assertEquals(ShelfMeasure.TOP_RATED, state.measure)
        assertEquals(listOf("l1"), state.items.map { (it as SourceShelfItem.Connected).book.id })
        assertEquals(listOf(BookSource.LITRES to 0), repo.popularCalls)
        assertTrue(charts.nativeCalls.isEmpty())

        // Subsequent calls are no-ops (idempotent for recomposition).
        viewModel.applyInitialSelection("apple", "POPULAR")
        advanceUntilIdle()
        assertEquals(ShelfSource.LITRES, viewModel.uiState.value.selectedSource)
        assertEquals(ShelfMeasure.TOP_RATED, viewModel.uiState.value.measure)
    }

    @Test
    fun applyInitialSelectionUnknownSourceKeepsDefaultAndIgnoresUnknownMeasure() = runTest {
        val charts = FakeChartsLoader()
        val viewModel = vm(charts)
        viewModel.applyInitialSelection("unknown-source", "NOT_A_MEASURE")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(ShelfSource.AUDIBLE, state.selectedSource)
        assertEquals(ShelfMeasure.TOP_RATED, state.measure)
    }

    @Test
    fun resolvedRatingsUseMatchingEntriesFromEveryAlreadyLoadedPool() = runTest {
        val audible = listing("audible-shared", ExternalProviderId.AUDIBLE).copy(
            title = "Shared recording",
            author = "Shared Author",
            narrator = "Shared Narrator",
            language = "en",
            rating = AttributedRating("Audible", 4.6, 5.0, 120, RatingScope.RECORDING),
        )
        val apple = listing("apple-target", ExternalProviderId.APPLE_BOOKS).copy(
            title = "Shared recording",
            author = "Shared Author",
            narrator = "Shared Narrator",
            language = "en",
            rating = null,
        )
        val charts = FakeChartsLoader().apply {
            nativeByMarket["US"] = listOf(
                PopularRanking.Ranked.ChartRanked(
                    listing = audible,
                    measure = PopularRanking.Measure.AUDIBLE_BESTSELLERS,
                    feedPosition = 4,
                ),
            )
            ratingsResult = listOf(apple)
        }
        val viewModel = vm(charts)
        advanceUntilIdle()
        viewModel.selectMeasure(ShelfMeasure.POPULAR)
        advanceUntilIdle()

        val audibleState = viewModel.uiState.value
        val audibleItem = audibleState.items.single()
        assertEquals(4.6, audibleState.resolvedRatings.getValue(audibleItem.key).score, 0.0)
        assertEquals(5, (audibleItem as SourceShelfItem.External).detailRank)

        viewModel.selectSource(ShelfSource.APPLE)
        advanceUntilIdle()

        val appleState = viewModel.uiState.value
        val appleItem = appleState.items.single()
        val resolved = appleState.resolvedRatings.getValue(appleItem.key)
        assertEquals(4.6, resolved.score, 0.0)
        assertEquals("Audible US", resolved.provider)
        assertEquals(1, (appleItem as SourceShelfItem.External).detailRank)
        assertEquals(1, charts.nativeCalls.size)
        assertEquals(1, charts.ratingsCalls.size)
    }
}
