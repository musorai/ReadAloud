// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.DiscoverPoolRepository
import org.readaloud.app.data.repository.RatingSnapshotStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ListingSeries
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RANK_DETAIL
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.ExternalChartsLoader
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.MapProviderObservationRepo
import org.readaloud.app.testing.TestSettingsRepository
import org.readaloud.app.util.DiscoveryClock

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverCollectionViewModelTest {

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
        var nativeError: Exception? = null
        var nativeGate: CompletableDeferred<Unit>? = null
        val nativeCalls = mutableListOf<String>()
        val ratingsCalls = mutableListOf<Pair<ExternalProviderId, String>>()

        override suspend fun load(storefront: String): List<PopularRanking.Ranked.ChartRanked> =
            loadNative(storefront)

        override suspend fun loadNative(storefront: String): List<PopularRanking.Ranked.ChartRanked> {
            nativeCalls += storefront
            nativeGate?.await()
            nativeError?.let { throw it }
            return nativeByMarket[storefront].orEmpty()
        }

        override suspend fun loadRatings(
            provider: ExternalProviderId,
            storefront: String,
        ): List<ExternalListing> {
            ratingsCalls += provider to storefront
            return emptyList()
        }
    }

    private class FakeBookRepo : BookRepository {
        var popularBooks: List<Book> = emptyList()
        var popularError: Exception? = null
        val popularCalls = mutableListOf<Pair<BookSource, Int>>()
        val newReleaseCalls = mutableListOf<Pair<BookSource, Int>>()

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
        ): SourcePage {
            newReleaseCalls += source to page
            TODO()
        }

        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails = TODO()
        override fun getBookmarks(): Flow<List<Book>> = TODO()
        override suspend fun setBookmarked(book: Book, bookmarked: Boolean) = TODO()
        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? = TODO()
        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? = TODO()
    }

    private inner class Harness(
        initialSettings: AppSettings = AppSettings(discoveryStorefront = "US"),
    ) {
        val charts = FakeChartsLoader()
        val books = FakeBookRepo()
        val settings = TestSettingsRepository(initialSettings)
        val profileStore = DiscoveryProfileStore(InMemoryPreferencesDataStore())
        val observations = MapProviderObservationRepo { NOW_MS }
        val clock = DiscoveryClock { NOW_MS }
        val pools = DiscoverPoolRepository(charts, books, clock)
        val snapshots = RatingSnapshotStore(
            observations,
            Json { ignoreUnknownKeys = true },
            clock,
        )

        fun viewModel() = DiscoverCollectionViewModel(
            pools = pools,
            snapshots = snapshots,
            settingsRepository = settings,
            profileStore = profileStore,
            clock = clock,
        )
    }

    private fun listing(
        id: String,
        position: String? = "1",
        seriesId: String = "series-$id",
        seriesName: String = "Series $id",
        score: Double? = 4.5,
        measure: PopularRanking.Measure = PopularRanking.Measure.AUDIBLE_BESTSELLERS,
        feedPosition: Int = 0,
    ): PopularRanking.Ranked.ChartRanked = PopularRanking.Ranked.ChartRanked(
        listing = ExternalListing(
            provider = ExternalProviderId.AUDIBLE,
            storefront = "US",
            listingId = id,
            title = "Title $id",
            author = "Author $id",
            narrator = null,
            coverUrl = "https://example.com/$id.jpg",
            detailUrl = "https://www.audible.com/pd/$id",
            price = null,
            currency = null,
            rating = score?.let {
                AttributedRating("Audible", it, 5.0, 100, RatingScope.RECORDING)
            },
            language = null,
            series = listOf(ListingSeries(seriesId, seriesName, position)),
        ),
        measure = measure,
        feedPosition = feedPosition,
    )

    private fun litresBook(
        id: String,
        position: String? = "1",
        seriesName: String? = "Series $id",
        score: Double? = 4.5,
    ) = Book(
        id = id,
        source = BookSource.LITRES,
        title = "Book $id",
        author = "Author $id",
        seriesName = seriesName,
        seriesPosition = position,
        rating = score,
        ratingCount = score?.let { 25 },
    )

    @Test
    fun pureProjectionAcceptsOnlyStrictTrimmedBookOnePosition() {
        val rows = listOf(
            listing("plain", position = "1"),
            listing("trimmed", position = " 1\t"),
            listing("decimal", position = "1.0"),
            listing("half", position = "1.5"),
            listing("second", position = "2"),
            listing("unknown", position = null),
            listing("blank", position = " "),
        )

        val items = seriesStartersFromPools(rows, emptyList())

        assertEquals(listOf("plain", "trimmed"), items.externalIds())
    }

    @Test
    fun pureProjectionSortsVerifiedStartersByPublishedRating() {
        val rows = listOf(
            listing("not-a-starter", position = "2", feedPosition = 0),
            listing(
                "low-score-first",
                score = 4.1,
                measure = PopularRanking.Measure.AUDIBLE_TOP_RATED,
                feedPosition = 6,
            ),
            listing("high-score-second", score = 4.9, feedPosition = 2),
        )

        val items = seriesStartersFromPools(rows, emptyList())
        val first = items.first() as SourceShelfItem.External
        val second = items[1] as SourceShelfItem.External

        assertEquals(listOf("high-score-second", "low-score-first"), items.externalIds())
        assertEquals(PopularRanking.Measure.AUDIBLE_TOP_RATED.name, second.detailMeasure)
        assertEquals(7, second.detailRank)
        assertEquals(3, first.detailRank)
    }

    @Test
    fun pureProjectionDedupesBySeriesIdentityThenListingId() {
        val rows = listOf(
            listing("same-series-a", seriesId = "shared-id", seriesName = "One"),
            listing("same-series-b", seriesId = "shared-id", seriesName = "One"),
            listing("same-name-a", seriesId = "", seriesName = "Shared Name"),
            listing("same-name-b", seriesId = "", seriesName = " shared  name "),
            listing("duplicate-listing", seriesId = "first-id", seriesName = "First"),
            listing("duplicate-listing", seriesId = "second-id", seriesName = "Second"),
            listing("fallback-a", seriesId = "", seriesName = ""),
            listing("fallback-b", seriesId = "", seriesName = ""),
        )

        val items = seriesStartersFromPools(rows, emptyList())

        assertEquals(
            listOf("same-series-a", "same-name-a", "duplicate-listing", "fallback-a", "fallback-b"),
            items.externalIds(),
        )
    }

    @Test
    fun pureProjectionMapsLitresBookOneAndCapsCombinedResult() {
        val litres = listOf(
            litresBook("litres-first", position = " 1 "),
            litresBook("litres-decimal", position = "1.0"),
            litresBook("litres-second", position = "2"),
            litresBook("litres-duplicate", seriesName = "series litres-first"),
        )
        val twoAudible = listOf(listing("a1"), listing("a2"))

        val combined = seriesStartersFromPools(twoAudible, litres, limit = 3)
        assertEquals(listOf("a1", "a2"), combined.externalIds())
        val connected = combined.last() as SourceShelfItem.Connected
        assertEquals("litres-first", connected.book.id)

        val cappedAtDefault = seriesStartersFromPools(
            audibleRows = (0 until 60).map { listing("a$it") },
            litresBooks = emptyList(),
        )
        assertEquals(50, cappedAtDefault.size)
        assertEquals((0 until 50).map { "a$it" }, cappedAtDefault.externalIds())
    }

    @Test
    fun unknownCollectionDoesNotTouchPoolsOrSnapshots() = runTest {
        val harness = Harness()
        val viewModel = harness.viewModel()

        viewModel.open("unknown_spec", "US")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.unknown)
        assertTrue(state.loadedOnce)
        assertFalse(state.isLoading)
        assertTrue(state.items.isEmpty())
        assertTrue(harness.charts.nativeCalls.isEmpty())
        assertTrue(harness.charts.ratingsCalls.isEmpty())
        assertTrue(harness.books.popularCalls.isEmpty())
        assertTrue(harness.books.newReleaseCalls.isEmpty())
        assertTrue(harness.observations.freshPartitionCalls.isEmpty())
    }

    @Test
    fun disabledChartsSkipAudibleAndEnabledLitresStillLoads() = runTest {
        val harness = Harness()
        harness.profileStore.setChartsEnabled(false)
        harness.settings.setSourceEnabled(BookSource.LITRES.name, true)
        harness.books.popularBooks = listOf(
            litresBook("litres-one"),
            litresBook("litres-two", position = "2"),
        )
        val viewModel = harness.viewModel()

        viewModel.open("series_starters", "US")
        awaitLoaded(viewModel)

        assertTrue(harness.charts.nativeCalls.isEmpty())
        assertTrue(harness.charts.ratingsCalls.isEmpty())
        assertEquals(listOf(BookSource.LITRES to 0), harness.books.popularCalls)
        assertEquals(listOf("litres-one"), viewModel.uiState.value.items.connectedIds())
        assertFalse(viewModel.uiState.value.isLoading)
        assertTrue(viewModel.uiState.value.loadedOnce)
    }

    @Test
    fun disabledLitresSkipsItsPoolAndAllSourcesDisabledFinishEmpty() = runTest {
        val audibleOnly = Harness()
        audibleOnly.charts.nativeByMarket["US"] = listOf(listing("audible-one"))
        val viewModel = audibleOnly.viewModel()
        viewModel.open("series_starters", "US")
        awaitLoaded(viewModel)

        assertEquals(listOf("audible-one"), viewModel.uiState.value.items.externalIds())
        assertTrue(audibleOnly.books.popularCalls.isEmpty())

        val empty = Harness()
        empty.profileStore.setChartsEnabled(false)
        val emptyViewModel = empty.viewModel()
        emptyViewModel.open("series_starters", "US")
        awaitLoaded(emptyViewModel)

        assertTrue(emptyViewModel.uiState.value.items.isEmpty())
        assertFalse(emptyViewModel.uiState.value.isLoading)
        assertTrue(emptyViewModel.uiState.value.loadedOnce)
        assertTrue(empty.charts.nativeCalls.isEmpty())
        assertTrue(empty.books.popularCalls.isEmpty())
    }

    @Test
    fun poolFailuresAreIndependentAndNeverLeaveLoadingStuck() = runTest {
        val audibleFails = Harness()
        audibleFails.settings.setSourceEnabled(BookSource.LITRES.name, true)
        audibleFails.charts.nativeError = IllegalStateException("Audible unavailable")
        audibleFails.books.popularBooks = listOf(litresBook("surviving-litres"))
        val first = audibleFails.viewModel()
        first.open("series_starters", "US")
        awaitLoaded(first)

        assertEquals(listOf("surviving-litres"), first.uiState.value.items.connectedIds())
        assertFalse(first.uiState.value.isLoading)
        assertTrue(first.uiState.value.loadedOnce)

        val litresFails = Harness()
        litresFails.settings.setSourceEnabled(BookSource.LITRES.name, true)
        litresFails.charts.nativeByMarket["US"] = listOf(listing("surviving-audible"))
        litresFails.books.popularError = IllegalStateException("Litres unavailable")
        val second = litresFails.viewModel()
        second.open("series_starters", "US")
        awaitLoaded(second)

        assertEquals(listOf("surviving-audible"), second.uiState.value.items.externalIds())
        assertFalse(second.uiState.value.isLoading)
        assertTrue(second.uiState.value.loadedOnce)
    }

    @Test
    fun freshSnapshotResolvesAudibleRowByExactListingId() = runTest {
        val harness = Harness()
        harness.charts.nativeByMarket["US"] = listOf(listing("audible-unrated"))
        harness.snapshots.save(
            listOf(
                SourceRatingEntry(
                    providerId = ExternalProviderId.AUDIBLE.name,
                    storefront = "US",
                    label = "Audible US",
                    rating = AttributedRating("Audible US", 4.7, 5.0, 250, RatingScope.RECORDING),
                    title = "Title audible-unrated",
                    author = "Author audible-unrated",
                    listingId = "audible-unrated",
                    rankFreshness = RANK_DETAIL,
                    observedAtEpochMs = NOW_MS,
                ),
            ),
        )
        val viewModel = harness.viewModel()

        viewModel.open("series_starters", "US")
        awaitLoaded(viewModel)

        val state = viewModel.uiState.value
        val item = state.items.single()
        val resolved = state.resolvedRatings[item.key]
        assertNotNull(resolved)
        assertEquals(4.7, resolved!!.display.score, 0.0)
        assertEquals(250, resolved.display.voteCount)
    }

    @Test
    fun repeatedOpenIsIdempotentAndRecreatedViewModelReusesWarmPools() = runTest {
        val harness = Harness()
        val gate = CompletableDeferred<Unit>()
        harness.charts.nativeGate = gate
        harness.charts.nativeByMarket["US"] = listOf(listing("cached-starter"))
        val first = harness.viewModel()

        first.open("series_starters", "US")
        runCurrent()
        assertEquals(listOf("US"), harness.charts.nativeCalls)
        first.open("series_starters", "US")
        runCurrent()
        assertEquals(listOf("US"), harness.charts.nativeCalls)

        gate.complete(Unit)
        awaitLoaded(first)
        first.open("series_starters", "US")
        advanceUntilIdle()
        assertEquals(listOf("US"), harness.charts.nativeCalls)
        assertEquals(listOf("cached-starter"), first.uiState.value.items.externalIds())

        val recreated = harness.viewModel()
        recreated.open("series_starters", "US")
        awaitLoaded(recreated)

        assertEquals(listOf("cached-starter"), recreated.uiState.value.items.externalIds())
        assertEquals(listOf("US"), harness.charts.nativeCalls)
    }

    @Test
    fun configSignatureChangesReloadAndRemoveDisabledSourceItems() = runTest {
        val harness = Harness()
        harness.settings.setSourceEnabled(BookSource.LITRES.name, true)
        harness.charts.nativeByMarket["US"] = listOf(listing("audible-one"))
        harness.books.popularBooks = listOf(litresBook("litres-one"))
        val viewModel = harness.viewModel()
        viewModel.open("series_starters", "US")
        awaitLoaded(viewModel)
        assertEquals(2, viewModel.uiState.value.items.size)
        assertEquals(1, harness.charts.nativeCalls.size)
        assertEquals(1, harness.books.popularCalls.size)

        harness.profileStore.setChartsEnabled(false)
        awaitLoaded(viewModel)
        assertEquals(listOf("litres-one"), viewModel.uiState.value.items.connectedIds())
        assertTrue(viewModel.uiState.value.items.none { it is SourceShelfItem.External })
        assertEquals(1, harness.charts.nativeCalls.size)
        assertEquals(1, harness.books.popularCalls.size)

        harness.profileStore.setChartsEnabled(true)
        awaitLoaded(viewModel)
        assertEquals(2, viewModel.uiState.value.items.size)
        assertEquals(1, harness.charts.nativeCalls.size)

        harness.settings.setSourceEnabled(BookSource.LITRES.name, false)
        awaitLoaded(viewModel)
        assertEquals(listOf("audible-one"), viewModel.uiState.value.items.externalIds())
        assertTrue(viewModel.uiState.value.items.none { it is SourceShelfItem.Connected })
        assertEquals(1, harness.books.popularCalls.size)
        assertFalse(viewModel.uiState.value.isLoading)
        assertTrue(viewModel.uiState.value.loadedOnce)
    }

    private fun TestScope.awaitLoaded(viewModel: DiscoverCollectionViewModel): DiscoverCollectionUiState {
        repeat(200) {
            testScheduler.advanceUntilIdle()
            val state = viewModel.uiState.value
            if (state.loadedOnce && !state.isLoading) return state
            // Snapshot JSON decoding uses Dispatchers.Default, outside the test scheduler.
            Thread.sleep(5)
        }
        error("Timed out waiting for collection load: ${viewModel.uiState.value}")
    }

    private fun List<SourceShelfItem>.externalIds(): List<String> =
        filterIsInstance<SourceShelfItem.External>().map { it.listing.listingId }

    private fun List<SourceShelfItem>.connectedIds(): List<String> =
        filterIsInstance<SourceShelfItem.Connected>().map { it.book.id }

    private companion object {
        const val NOW_MS = 1_000_000L
    }

    @Test
    fun conversationsWithZsExcludedWhenOutsideInterestsOrUnratedAndBestRatedLead() {
        val convo = listing("convo-z", score = 4.95, feedPosition = 0).let { row ->
            row.copy(listing = row.listing.copy(title = "Conversations with Z's", genres = listOf("Comedy & Humor", "Arts & Entertainment")))
        }
        val unratedSciFi = listing("unrated-sf", score = null, feedPosition = 1).let { row ->
            row.copy(listing = row.listing.copy(genres = listOf("Science Fiction & Fantasy")))
        }
        val sciFiA = listing("sf-a", score = 4.72, feedPosition = 2).let { row ->
            row.copy(listing = row.listing.copy(genres = listOf("Science Fiction & Fantasy")))
        }
        val sciFiB = listing("sf-b", score = 4.86, feedPosition = 5).let { row ->
            row.copy(listing = row.listing.copy(genres = listOf("Science Fiction & Fantasy")))
        }
        val selected = seriesStartersFromPools(
            listOf(convo, unratedSciFi, sciFiA, sciFiB), emptyList(),
            interestGenreIds = setOf("fantasy_scifi"),
        )
        assertEquals(listOf("sf-b", "sf-a"), selected.externalIds())
    }

    @Test
    fun lowVoteCountStartersAreExcludedFromRecommendations() {
        val lowVotes = listing("low-votes").let { row ->
            row.copy(listing = row.listing.copy(rating = AttributedRating("Audible", 4.9, 5.0, 5, RatingScope.RECORDING)))
        }
        assertTrue(seriesStartersFromPools(listOf(lowVotes), emptyList()).isEmpty())
    }

    @Test
    fun seriesStartersCanUseResolvedSnapshotRatingWhenNativeRatingAbsent() {
        val unratedNative = listing("resolved-only", score = null)
        val items = seriesStartersFromPools(
            listOf(unratedNative), emptyList(),
            ratingFor = {
                AttributedRating("Audible", 4.7, 5.0, 250, RatingScope.RECORDING)
            },
        )
        assertEquals(listOf("resolved-only"), items.externalIds())
    }

}
