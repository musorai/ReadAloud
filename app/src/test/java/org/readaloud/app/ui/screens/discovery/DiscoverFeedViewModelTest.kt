// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.DiscoverPoolRepository
import org.readaloud.app.data.repository.IaNewReleaseAvailability
import org.readaloud.app.data.repository.RatingSnapshotPayload
import org.readaloud.app.data.repository.RatingSnapshotStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryGenres
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.DiscoverySourceMode
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RANK_SNAPSHOT_DEFAULT
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.ExternalChartsLoader
import org.readaloud.app.domain.repository.FollowCoverSource
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.StoredUpdateCountSource
import org.readaloud.app.domain.repository.UpdateRepository
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.MapProviderObservationRepo
import org.readaloud.app.testing.TestSettingsRepository
import org.readaloud.app.util.DiscoveryClock

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverFeedViewModelTest {

    private lateinit var mainDispatcher: TestDispatcher
    private val createdViewModels = mutableListOf<DiscoverFeedViewModel>()

    @Before
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        val jobs = createdViewModels.mapNotNull { it.viewModelScope.coroutineContext[Job] }
        jobs.forEach { it.cancel() }
        val deadline = System.nanoTime() + 5_000_000_000L
        while (jobs.any { !it.isCompleted }) {
            mainDispatcher.scheduler.advanceUntilIdle()
            if (System.nanoTime() > deadline) {
                throw AssertionError("ViewModel jobs did not stop before Main reset")
            }
            Thread.sleep(1L)
        }
        createdViewModels.clear()
        Dispatchers.resetMain()
    }

    private class FakeChartsLoader : ExternalChartsLoader {
        var nativeByMarket: MutableMap<String, List<PopularRanking.Ranked.ChartRanked>> = mutableMapOf()
        var ratingsResult: List<ExternalListing> = emptyList()
        var nativeError: Throwable? = null
        var ratingsError: Throwable? = null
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
            ratingsError?.let { throw it }
            return ratingsResult
        }
    }

    private class FakeBookRepo : BookRepository {
        var popularBooks: List<Book> = emptyList()
        var popularError: Throwable? = null
        var popularGate: CompletableDeferred<Unit>? = null
        val popularCalls = mutableListOf<Pair<BookSource, Int>>()

        override suspend fun getPopularFreeFeed(source: BookSource, page: Int): SourcePage {
            popularCalls += source to page
            require(source == BookSource.LITRES)
            popularGate?.also { popularGate = null }?.let { gate ->
                // The VM generation guard must be sufficient even when a provider
                // finishes after its caller was cancelled.
                withContext(NonCancellable) { gate.await() }
            }
            popularError?.let { throw it }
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

    private class FakeDiscoveryRepo(
        private val enabled: () -> List<BookSource>,
    ) : DiscoveryRepository {
        val queries = mutableListOf<DiscoveryQuery>()
        val streamQueries = mutableListOf<DiscoveryQuery>()
        var handler: suspend (DiscoveryQuery) -> DiscoveryResults = { DiscoveryResults() }

        override suspend fun search(query: DiscoveryQuery): DiscoveryResults {
            queries += query
            check(query.sources.isNotEmpty()) { "An empty source scope means all sources" }
            return handler(query)
        }

        override fun searchStream(query: DiscoveryQuery): Flow<DiscoveryResults> = flow {
            streamQueries += query
            emit(search(query))
        }

        override suspend fun enabledSources(): List<BookSource> = enabled()
    }

    private class FakeUpdateRepository(
        val events: MutableStateFlow<List<UpdateEvent>>,
    ) : UpdateRepository {
        var markAllSeenCalls = 0

        override fun observeEvents(): Flow<List<UpdateEvent>> = events
        override fun observeUnseenCount(): Flow<Int> = TODO()
        override suspend fun get(id: String): UpdateEvent? = TODO()
        override suspend fun recordIfAbsent(event: UpdateEvent): Boolean = TODO()
        override suspend fun markSeen(id: String) = TODO()
        override suspend fun markAllSeen() {
            markAllSeenCalls++
        }
        override suspend fun dismiss(id: String) = TODO()
    }

    private class FakeFollowRepository(
        val follows: MutableStateFlow<List<Follow>>,
    ) : FollowRepository {
        override fun observeFollows(): Flow<List<Follow>> = follows
        override fun observeFollows(type: FollowEntityType): Flow<List<Follow>> = TODO()
        override suspend fun isFollowing(
            type: FollowEntityType,
            source: BookSource,
            externalId: String,
        ): Boolean = TODO()
        override suspend fun follow(
            type: FollowEntityType,
            source: BookSource,
            externalId: String,
            displayName: String,
        ) = TODO()
        override suspend fun unfollow(type: FollowEntityType, source: BookSource, externalId: String) = TODO()
        override suspend fun setPartner(
            type: FollowEntityType,
            source: BookSource,
            externalId: String,
            partner: org.readaloud.app.domain.model.SeriesPartner?,
        ) = TODO()
    }

    private class FakeFollowCoverSource : FollowCoverSource {
        val calls = mutableListOf<List<UpdateEvent>>()
        var result: Map<String, String?> = emptyMap()
        var error: Exception? = null

        override suspend fun coverUrlsFor(events: List<UpdateEvent>): Map<String, String?> {
            calls += events
            error?.let { throw it }
            return result
        }
    }

    private class FakeStoredUpdateCountSource(
        private val count: MutableStateFlow<Int>,
    ) : StoredUpdateCountSource {
        override fun storedCount(): Flow<Int> = count
    }

    private inner class Fixture(
        initialSettings: AppSettings = AppSettings(
            discoveryStorefront = "US",
            enabledSources = listOf(BookSource.LIBRIVOX.name),
        ),
        var iaManifestAvailable: Boolean = true,
    ) {
        var nowMs = 1_000_000L
        val clock = DiscoveryClock { nowMs }
        val settings = TestSettingsRepository(initialSettings)
        val profileStore = DiscoveryProfileStore(InMemoryPreferencesDataStore())
        val charts = FakeChartsLoader()
        val books = FakeBookRepo()
        val discovery = FakeDiscoveryRepo { DiscoveryScope.enabledSources(settings.state.value) }
        val observations = MapProviderObservationRepo { nowMs }
        val snapshots = RatingSnapshotStore(observations, Json { ignoreUnknownKeys = true }, clock)
        val pools = DiscoverPoolRepository(charts, books, clock)
        val updateEvents = MutableStateFlow<List<UpdateEvent>>(emptyList())
        val follows = MutableStateFlow<List<Follow>>(emptyList())
        val storedUpdateCount = MutableStateFlow(0)
        val updateRepository = FakeUpdateRepository(updateEvents)
        val followRepository = FakeFollowRepository(follows)
        val followCoverSource = FakeFollowCoverSource()
        val storedCountSource = FakeStoredUpdateCountSource(storedUpdateCount)
        private val iaAvailability = object : IaNewReleaseAvailability {
            override fun hasApprovedCollections(): Boolean = iaManifestAvailable
        }

        fun viewModel(
            pools: DiscoverPoolRepository = this.pools,
            discovery: DiscoveryRepository = this.discovery,
            settings: TestSettingsRepository = this.settings,
            profileStore: DiscoveryProfileStore = this.profileStore,
            snapshots: RatingSnapshotStore = this.snapshots,
            updateRepository: UpdateRepository = this.updateRepository,
            followRepository: FollowRepository = this.followRepository,
            followCoverSource: FollowCoverSource = this.followCoverSource,
            storedCountSource: StoredUpdateCountSource = this.storedCountSource,
            liveRatingLookup: org.readaloud.app.data.repository.LiveRatingLookup = org.readaloud.app.data.repository.NoOpLiveRatingLookup,
        ): DiscoverFeedViewModel = DiscoverFeedViewModel(
            pools = pools,
            discoveryRepository = discovery,
            snapshots = snapshots,
            settingsRepository = settings,
            profileStore = profileStore,
            iaAvailability = iaAvailability,
            clock = clock,
            updateRepository = updateRepository,
            followRepository = followRepository,
            followCoverSource = followCoverSource,
            storedCountSource = storedCountSource,
            liveRatingLookup = liveRatingLookup,
        ).also { createdViewModels += it }
    }

    private fun updateEvent(
        id: String,
        createdAt: Long,
        dismissed: Boolean = false,
    ) = UpdateEvent(
        id = id,
        bookSource = BookSource.LITRES,
        bookId = id,
        title = "Title $id",
        author = "Author $id",
        reasonType = FollowEntityType.AUTHOR,
        reasonLabel = "Followed author",
        createdAt = createdAt,
        seen = false,
        dismissed = dismissed,
    )

    private fun follow(id: String = "follow-1") = Follow(
        id = id,
        type = FollowEntityType.AUTHOR,
        source = BookSource.LITRES,
        externalId = id,
        displayName = "Author One",
        followedAt = 1L,
    )

    private fun listing(
        id: String,
        provider: ExternalProviderId = ExternalProviderId.APPLE_BOOKS,
        market: String = "US",
        title: String = "Title $id",
        author: String = "Author $id",
        narrator: String? = "Narrator $id",
        language: String? = "en",
        coverUrl: String? = "https://example.com/$id.jpg",
        score: Double? = null,
        votes: Int? = null,
    ) = ExternalListing(
        provider = provider,
        storefront = market,
        listingId = id,
        title = title,
        author = author,
        narrator = narrator,
        coverUrl = coverUrl,
        detailUrl = if (provider == ExternalProviderId.AUDIBLE) {
            "https://www.audible.com/pd/$id"
        } else {
            "https://books.apple.com/us/audiobook/id$id"
        },
        price = null,
        currency = null,
        rating = score?.let {
            AttributedRating(provider.displayName, it, 5.0, votes, RatingScope.RECORDING)
        },
        language = language,
    )

    private fun chartRow(
        id: String = "row",
        measure: PopularRanking.Measure = PopularRanking.Measure.AUDIBLE_BESTSELLERS,
        position: Int = 0,
        listing: ExternalListing = listing(id, ExternalProviderId.AUDIBLE),
    ) = PopularRanking.Ranked.ChartRanked(
        listing = listing,
        measure = measure,
        feedPosition = position,
    )

    private fun book(
        id: String,
        source: BookSource = BookSource.LIBRIVOX,
        title: String = "Title $id",
        author: String = "Author $id",
        narrator: String? = "Narrator $id",
        language: String? = "en",
        coverUrl: String? = "https://example.com/$id.jpg",
        addedAt: Long? = null,
        score: Double? = null,
        votes: Int? = null,
    ) = Book(
        id = id,
        source = source,
        title = title,
        author = author,
        narrator = narrator,
        language = language,
        coverUrl = coverUrl,
        addedAt = addedAt,
        rating = score,
        ratingCount = votes,
        url = when (source) {
            BookSource.LITRES -> "https://litres.ru/book/$id"
            BookSource.AKNINGA -> "https://akniga.org/book/$id"
            BookSource.KNIGAVUHE -> "https://knigavuhe.org/book/$id"
            else -> null
        },
    )

    private suspend fun TestScope.awaitRealCondition(
        message: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            if (System.nanoTime() > deadline) throw AssertionError(message)
            runCurrent()
            withContext(Dispatchers.IO) { Thread.sleep(5L) }
        }
        runCurrent()
    }

    @Test
    fun followRowsAreCappedAndCoverLookupRunsOnceForDistinctInputs() = runTest {
        val fixture = Fixture()
        fixture.updateEvents.value = listOf(
            updateEvent("e1", createdAt = 100L),
            updateEvent("e2", createdAt = 200L),
            updateEvent("e3", createdAt = 300L),
            updateEvent("e4", createdAt = 400L, dismissed = true),
        )
        fixture.storedUpdateCount.value = 4
        fixture.followCoverSource.result = mapOf(
            "LITRES:e1" to "e1.jpg",
            "LITRES:e2" to "e2.jpg",
            "LITRES:e3" to "e3.jpg",
            "LITRES:stale" to "stale.jpg",
        )

        val viewModel = fixture.viewModel()
        advanceUntilIdle()

        val state = viewModel.uiState.value.followModule
        assertEquals(FollowModuleMode.ROWS, state.mode)
        assertEquals(listOf("e3", "e2", "e1"), state.rows.map { it.id })
        assertEquals(setOf("LITRES:e1", "LITRES:e2", "LITRES:e3"), state.covers.keys)
        assertEquals(listOf(listOf("e3", "e2", "e1")), fixture.followCoverSource.calls.map { call -> call.map { it.id } })

        fixture.updateEvents.value = fixture.updateEvents.value.toList()
        advanceUntilIdle()

        assertEquals(1, fixture.followCoverSource.calls.size)
        assertEquals(0, fixture.updateRepository.markAllSeenCalls)
    }

    @Test
    fun dismissalHistoryGuardAndColdStartTransitionsNeverNag() = runTest {
        val fixture = Fixture()
        fixture.updateEvents.value = listOf(updateEvent("e1", createdAt = 100L))
        fixture.storedUpdateCount.value = 1
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        assertEquals(FollowModuleMode.ROWS, viewModel.uiState.value.followModule.mode)

        fixture.updateEvents.value = emptyList()
        advanceUntilIdle()
        assertEquals(FollowModuleMode.HIDDEN, viewModel.uiState.value.followModule.mode)

        fixture.storedUpdateCount.value = 0
        advanceUntilIdle()
        assertEquals(FollowModuleMode.COLD_CARD, viewModel.uiState.value.followModule.mode)

        fixture.follows.value = listOf(follow())
        advanceUntilIdle()
        assertEquals(FollowModuleMode.HIDDEN, viewModel.uiState.value.followModule.mode)
        assertEquals(0, fixture.updateRepository.markAllSeenCalls)
    }

    @Test
    fun coverFailureKeepsFollowRowsWithPlaceholderCovers() = runTest {
        val fixture = Fixture()
        fixture.updateEvents.value = listOf(
            updateEvent("e1", createdAt = 100L),
            updateEvent("e2", createdAt = 200L),
        )
        fixture.storedUpdateCount.value = 2
        fixture.followCoverSource.error = IllegalStateException("Room unavailable")

        val viewModel = fixture.viewModel()
        advanceUntilIdle()

        val state = viewModel.uiState.value.followModule
        assertEquals(FollowModuleMode.ROWS, state.mode)
        assertEquals(listOf("e2", "e1"), state.rows.map { it.id })
        assertTrue(state.covers.isEmpty())
        assertEquals(1, fixture.followCoverSource.calls.size)
        assertEquals(0, fixture.updateRepository.markAllSeenCalls)
    }

    @Test
    fun lazyM9BudgetAndIdempotentModuleStarts() = runTest {
        val fixture = Fixture(
            initialSettings = AppSettings(
                discoveryStorefront = "US",
                enabledSources = listOf(
                    BookSource.LIBRIVOX.name,
                    BookSource.INTERNET_ARCHIVE.name,
                ),
            ),
            iaManifestAvailable = false,
        )
        fixture.charts.nativeByMarket["US"] = listOf(chartRow("a1"))
        fixture.charts.ratingsResult = listOf(listing("p1"))
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        assertEquals(1, fixture.discovery.streamQueries.size)
        assertTrue(fixture.discovery.queries.all { it.canonicalGenreIds.isNotEmpty() })

        viewModel.ensureModuleStarted("pools")
        advanceUntilIdle()
        assertTrue(fixture.discovery.queries.all { it.canonicalGenreIds.isNotEmpty() })

        viewModel.ensureModuleStarted("new_releases")
        advanceUntilIdle()
        val releaseQueries = fixture.discovery.queries.filter { it.canonicalGenreIds.isEmpty() }
        assertEquals(1, releaseQueries.size)
        assertEquals(listOf(BookSource.LIBRIVOX), releaseQueries.single().sources)
        assertFalse(BookSource.INTERNET_ARCHIVE in viewModel.uiState.value.newReleasesAvailableSources)

        viewModel.ensureModuleStarted("new_releases")
        viewModel.ensureModuleStarted("new_releases")
        advanceUntilIdle()
        assertEquals(1, fixture.discovery.queries.count { it.canonicalGenreIds.isEmpty() })
    }

    @Test
    fun feedAndSourceShelfShareOnePoolSingleFlight() = runTest {
        val fixture = Fixture()
        val gate = CompletableDeferred<Unit>()
        fixture.charts.nativeGate = gate
        fixture.charts.nativeByMarket["US"] = listOf(
            chartRow("a1", PopularRanking.Measure.AUDIBLE_TOP_RATED).let { row ->
                row.copy(listing = row.listing.copy(rating = org.readaloud.app.domain.model.AttributedRating("Audible", 4.8, 5.0, 200, org.readaloud.app.domain.model.RatingScope.RECORDING)))
            },
        )
        fixture.charts.ratingsResult = listOf(listing("p1"))
        val feed = fixture.viewModel()
        val shelf = SourceChartsViewModel(fixture.pools, fixture.settings, fixture.profileStore)

        feed.ensureModuleStarted("pools")
        runCurrent()
        assertEquals(1, fixture.charts.nativeCalls.size)
        assertEquals(1, fixture.charts.ratingsCalls.size)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, fixture.charts.nativeCalls.size)
        assertEquals(listOf(ExternalProviderId.APPLE_BOOKS to "US"), fixture.charts.ratingsCalls)
        assertEquals(1, feed.uiState.value.audiblePool.size)
        assertEquals(1, shelf.uiState.value.items.size)
    }

    @Test
    fun audibleGateDoesNotBlockAppleAndPoolFailuresAreIsolated() = runTest {
        val gatedFixture = Fixture()
        val gate = CompletableDeferred<Unit>()
        gatedFixture.charts.nativeGate = gate
        gatedFixture.charts.nativeByMarket["US"] = listOf(chartRow("a1"))
        gatedFixture.charts.ratingsResult = listOf(listing("p1", score = 4.8, votes = 100))
        val gated = gatedFixture.viewModel()
        advanceUntilIdle()
        gated.ensureModuleStarted("pools")
        runCurrent()

        assertTrue(gated.uiState.value.audiblePool.isEmpty())
        assertEquals(listOf("p1"), gated.uiState.value.applePool.map { it.listingId })
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, gated.uiState.value.audiblePool.size)
        assertEquals(1, gated.uiState.value.applePool.size)

        val failedFixture = Fixture()
        failedFixture.charts.nativeError = IllegalStateException("Audible offline")
        failedFixture.charts.ratingsResult = listOf(listing("apple-ok", score = 4.7, votes = 50))
        val failed = failedFixture.viewModel()
        advanceUntilIdle()
        failed.ensureModuleStarted("pools")
        advanceUntilIdle()

        assertTrue(failed.uiState.value.audiblePool.isEmpty())
        assertEquals(listOf("apple-ok"), failed.uiState.value.applePool.map { it.listingId })
        val resolved = failed.uiState.value.ratingIndex.resolveListing(
            failedFixture.charts.ratingsResult.single().copy(rating = null),
        )
        assertNotNull(resolved)
        assertEquals(ExternalProviderId.APPLE_BOOKS.name, resolved!!.contributors.single().providerId)
    }

    @Test
    fun disablingLitresPurgesPoolsTabsAndRatingsBeforeLatePoolCompletion() = runTest {
        val fixture = Fixture(
            initialSettings = AppSettings(
                discoveryStorefront = "US",
                enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.LITRES.name),
            ),
        )
        val audible = listing(
            id = "audible-shared",
            provider = ExternalProviderId.AUDIBLE,
            title = "Shared recording",
            author = "Shared Author",
            narrator = "Shared Narrator",
            score = 4.6,
            votes = 100,
        )
        val litres = book(
            id = "litres-shared",
            source = BookSource.LITRES,
            title = "Shared recording",
            author = "Shared Author",
            narrator = "Shared Narrator",
            score = 4.8,
            votes = 80,
        )
        val appleTarget = listing(
            id = "apple-target",
            title = "Shared recording",
            author = "Shared Author",
            narrator = "Shared Narrator",
        )
        fixture.charts.nativeByMarket["US"] = listOf(chartRow(listing = audible))
        fixture.charts.ratingsResult = listOf(appleTarget)
        fixture.books.popularBooks = listOf(litres)
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        viewModel.ensureModuleStarted("pools")
        advanceUntilIdle()
        viewModel.selectChartsGlanceTab(ShelfSource.LITRES)
        assertEquals(ShelfSource.LITRES, viewModel.uiState.value.effectiveGlanceTab)
        assertEquals(
            setOf(ExternalProviderId.AUDIBLE.name, BookSource.LITRES.name),
            viewModel.uiState.value.ratingIndex.resolveListing(appleTarget)!!
                .contributors.map { it.providerId }.toSet(),
        )

        fixture.nowMs += 31 * 60 * 1000L
        val lateGate = CompletableDeferred<Unit>()
        fixture.books.popularGate = lateGate
        fixture.books.popularBooks = listOf(litres.copy(id = "late-litres"))
        fixture.settings.state.value = fixture.settings.state.value.copy(preferredLanguages = listOf("en"))
        runCurrent()
        assertEquals(2, fixture.books.popularCalls.size)

        fixture.settings.setSourceEnabled(BookSource.LITRES.name, false)
        runCurrent()
        val purged = viewModel.uiState.value
        assertTrue(purged.litresPool.isEmpty())
        assertFalse(ShelfSource.LITRES in chartGlanceTabs(purged.chartsEnabled, purged.litresEnabled))
        assertEquals(ShelfSource.APPLE, purged.effectiveGlanceTab)
        assertFalse(
            purged.ratingIndex.resolveListing(appleTarget)!!
                .contributors.any { it.providerId == BookSource.LITRES.name },
        )

        lateGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.litresPool.isEmpty())
        assertFalse(
            viewModel.uiState.value.ratingIndex.resolveListing(appleTarget)!!
                .contributors.any { it.providerId == BookSource.LITRES.name },
        )
    }

    @Test
    fun chartsDisabledSkipsAudibleAndKeepsAppleProviderCandidates() = runTest {
        val fixture = Fixture()
        fixture.profileStore.setChartsEnabled(false)
        val apple = listing("apple-rated", score = 4.9, votes = 200)
        fixture.charts.ratingsResult = listOf(apple)
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        viewModel.ensureModuleStarted("pools")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(fixture.charts.nativeCalls.isEmpty())
        assertTrue(state.audiblePool.isEmpty())
        assertFalse(state.chartsEnabled)
        assertEquals(listOf(ShelfSource.APPLE), chartGlanceTabs(state.chartsEnabled, state.litresEnabled))
        assertEquals(ShelfSource.APPLE, state.effectiveGlanceTab)
        assertEquals(
            ExternalProviderId.APPLE_BOOKS.name,
            state.ratingIndex.resolveListing(apple.copy(rating = null))!!.contributors.single().providerId,
        )

        val mosaics = mosaicSpecsForPools(
            classicsPool = listOf(book("c1", source = BookSource.AKNINGA), book("c2", source = BookSource.AKNINGA)),
            applePool = listOf(apple, listing("apple-two")),
            audiblePool = listOf(chartRow("a1"), chartRow("a2")),
            chartsEnabled = false,
            openClassicsSources = listOf(BookSource.AKNINGA),
        )
        assertEquals(listOf("classics", "apple"), mosaics.map { it.key })
        assertFalse(mosaics.any { it.key == "audible" })
    }

    @Test
    fun explicitZeroEnabledSourcesSuppressEveryPublicQuery() = runTest {
        val fixture = Fixture(
            initialSettings = AppSettings(
                discoverySourceMode = DiscoverySourceMode.EXPLICIT,
                enabledSources = emptyList(),
            ),
        )
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        viewModel.ensureModuleStarted("pools")
        viewModel.ensureModuleStarted("new_releases")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.zeroSourcesEnabled)
        assertTrue(viewModel.uiState.value.newReleasesAvailableSources.isEmpty())
        assertTrue(fixture.discovery.queries.isEmpty())
        assertTrue(fixture.books.popularCalls.isEmpty())
        assertTrue(fixture.charts.nativeCalls.isEmpty())
        assertTrue(fixture.charts.ratingsCalls.isEmpty())
    }

    @Test
    fun configSignatureIgnoresUnrelatedSettingsAndRefreshesForLanguages() = runTest {
        val fixture = Fixture()
        fixture.charts.nativeByMarket["US"] = listOf(chartRow("a1"))
        fixture.charts.ratingsResult = listOf(listing("p1"))
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        viewModel.ensureModuleStarted("pools")
        advanceUntilIdle()
        assertEquals(1, fixture.charts.nativeCalls.size)
        assertEquals(1, fixture.charts.ratingsCalls.size)

        fixture.settings.state.value = fixture.settings.state.value.copy(
            playbackSpeed = fixture.settings.state.value.playbackSpeed + 0.25f,
        )
        advanceUntilIdle()
        assertEquals(1, fixture.charts.nativeCalls.size)
        assertEquals(1, fixture.charts.ratingsCalls.size)

        fixture.nowMs += 31 * 60 * 1000L
        fixture.settings.state.value = fixture.settings.state.value.copy(preferredLanguages = listOf("en"))
        advanceUntilIdle()
        assertEquals(2, fixture.charts.nativeCalls.size)
        assertEquals(2, fixture.charts.ratingsCalls.size)
    }

    @Test
    fun poolSnapshotsUseDefaultRankAndWarmAnOfflineViewModel() = runTest {
        val fixture = Fixture(
            initialSettings = AppSettings(
                discoveryStorefront = "US",
                enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.LITRES.name),
            ),
        )
        val audible = listing(
            id = "warm-audible",
            provider = ExternalProviderId.AUDIBLE,
            score = 4.7,
            votes = 100,
        )
        fixture.charts.nativeByMarket["US"] = listOf(chartRow(listing = audible))
        fixture.charts.ratingsResult = listOf(listing("warm-apple", score = 4.5, votes = 50))
        fixture.books.popularBooks = listOf(
            book("warm-litres", source = BookSource.LITRES, score = 4.6, votes = 70),
        )
        val first = fixture.viewModel()
        advanceUntilIdle()
        first.ensureModuleStarted("pools")
        advanceUntilIdle()
        awaitRealCondition("pool snapshots were not saved") {
            fixture.observations.rows.filter { it.kind.name == "RATING" }
                .map { it.providerId }.toSet().containsAll(
                    setOf(
                        ExternalProviderId.AUDIBLE.name,
                        ExternalProviderId.APPLE_BOOKS.name,
                        BookSource.LITRES.name,
                    ),
                )
        }

        val savedRows = fixture.observations.rows.filter { it.kind.name == "RATING" }
        assertTrue(savedRows.isNotEmpty())
        assertTrue(savedRows.any { it.providerId == ExternalProviderId.AUDIBLE.name })
        assertTrue(savedRows.any { it.providerId == BookSource.LITRES.name })
        val ranks = savedRows.map { row ->
            Json.decodeFromString(RatingSnapshotPayload.serializer(), row.payloadJson).rankFreshness
        }
        assertTrue(ranks.all { it == RANK_SNAPSHOT_DEFAULT })

        val offlineCharts = FakeChartsLoader().apply {
            nativeError = IllegalStateException("offline")
            ratingsError = IllegalStateException("offline")
        }
        val offlinePools = DiscoverPoolRepository(offlineCharts, FakeBookRepo(), fixture.clock)
        val offlineSettings = TestSettingsRepository(fixture.settings.state.value)
        val second = fixture.viewModel(
            pools = offlinePools,
            discovery = FakeDiscoveryRepo { DiscoveryScope.enabledSources(offlineSettings.state.value) },
            settings = offlineSettings,
            profileStore = DiscoveryProfileStore(InMemoryPreferencesDataStore()),
        )
        advanceUntilIdle()
        awaitRealCondition("offline snapshot was not indexed") {
            second.uiState.value.ratingIndex.resolveListing(audible.copy(rating = null)) != null
        }
        assertNotNull(second.uiState.value.ratingIndex.resolveListing(audible.copy(rating = null)))
        second.ensureModuleStarted("pools")
        advanceUntilIdle()

        assertTrue(second.uiState.value.audiblePool.isEmpty())
        assertTrue(second.uiState.value.applePool.isEmpty())
        val resolved = second.uiState.value.ratingIndex.resolveListing(audible.copy(rating = null))
        assertNotNull(resolved)
        assertEquals(ExternalProviderId.AUDIBLE.name, resolved!!.contributors.single().providerId)
        assertEquals(RANK_SNAPSHOT_DEFAULT, resolved.contributors.single().rankFreshness)
    }

    @Test
    fun m9DropdownNonFeedZeroQueryAndRapidSwitchGenerationGuard() = runTest {
        val fixture = Fixture(
            initialSettings = AppSettings(
                discoveryStorefront = "US",
                enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.LITRES.name),
            ),
            iaManifestAvailable = false,
        )
        val libriVox = book("release-librivox")
        var releases = listOf(libriVox)
        fixture.discovery.handler = { DiscoveryResults(books = releases) }
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        assertEquals(
            listOf(null, BookSource.LIBRIVOX, BookSource.LITRES),
            newReleaseFilterOptions(viewModel.uiState.value.enabledSources),
        )
        assertEquals(listOf(BookSource.LIBRIVOX), viewModel.uiState.value.newReleasesAvailableSources)
        viewModel.ensureModuleStarted("new_releases")
        advanceUntilIdle()
        assertEquals(1, fixture.discovery.queries.count { it.canonicalGenreIds.isEmpty() })
        assertEquals(listOf(libriVox), viewModel.uiState.value.newReleasesItems)

        viewModel.selectNewReleasesSourceFilter(BookSource.LITRES)
        assertEquals(BookSource.LITRES, viewModel.uiState.value.newReleasesSourceFilter)
        assertTrue(viewModel.uiState.value.newReleasesItems.isEmpty())
        assertFalse(viewModel.uiState.value.newReleasesLoading)
        advanceUntilIdle()
        assertEquals(1, fixture.discovery.queries.count { it.canonicalGenreIds.isEmpty() })

        releases = emptyList()
        viewModel.selectNewReleasesSourceFilter(BookSource.LIBRIVOX)
        advanceUntilIdle()
        assertEquals(2, fixture.discovery.queries.count { it.canonicalGenreIds.isEmpty() })
        assertEquals(
            listOf(BookSource.LIBRIVOX),
            fixture.discovery.queries.last { it.canonicalGenreIds.isEmpty() }.sources,
        )
        assertTrue(viewModel.uiState.value.newReleasesItems.isEmpty())
        assertEquals(listOf(BookSource.LIBRIVOX, BookSource.LITRES), viewModel.uiState.value.enabledSources)

        releases = listOf(libriVox)
        viewModel.selectNewReleasesSourceFilter(null)
        advanceUntilIdle()
        assertEquals(3, fixture.discovery.queries.count { it.canonicalGenreIds.isEmpty() })
        assertEquals(
            listOf(BookSource.LIBRIVOX),
            fixture.discovery.queries.last { it.canonicalGenreIds.isEmpty() }.sources,
        )
        assertEquals(listOf(libriVox), viewModel.uiState.value.newReleasesItems)

        assertEquals(
            listOf(BookSource.LIBRIVOX),
            newReleasesTargetScope(null, listOf(BookSource.LIBRIVOX)),
        )
        assertEquals(
            listOf(BookSource.LIBRIVOX),
            newReleasesTargetScope(BookSource.LIBRIVOX, listOf(BookSource.LIBRIVOX)),
        )
        assertTrue(newReleasesTargetScope(BookSource.LITRES, listOf(BookSource.LIBRIVOX)).isEmpty())

        val raceFixture = Fixture(
            initialSettings = AppSettings(
                discoveryStorefront = "US",
                enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.AKNINGA.name),
            ),
            iaManifestAvailable = false,
        )
        val a = book("release-a", source = BookSource.LIBRIVOX)
        val b = book("release-b", source = BookSource.AKNINGA)
        val gateA = CompletableDeferred<Unit>()
        raceFixture.discovery.handler = { query ->
            when (query.sources) {
                listOf(BookSource.LIBRIVOX) -> {
                    withContext(NonCancellable) { gateA.await() }
                    DiscoveryResults(books = listOf(a))
                }
                listOf(BookSource.AKNINGA) -> DiscoveryResults(books = listOf(b))
                else -> DiscoveryResults(books = listOf(a, b))
            }
        }
        val race = raceFixture.viewModel()
        advanceUntilIdle()
        race.ensureModuleStarted("new_releases")
        advanceUntilIdle()
        race.selectNewReleasesSourceFilter(BookSource.LIBRIVOX)
        runCurrent()
        assertEquals(listOf(a), race.uiState.value.newReleasesItems)
        race.selectNewReleasesSourceFilter(BookSource.AKNINGA)
        advanceUntilIdle()
        assertEquals(listOf(b), race.uiState.value.newReleasesItems)
        gateA.complete(Unit)
        advanceUntilIdle()
        assertEquals(BookSource.AKNINGA, race.uiState.value.newReleasesSourceFilter)
        assertEquals(listOf(b), race.uiState.value.newReleasesItems)
        assertFalse(race.uiState.value.newReleasesLoading)
    }

    @Test
    fun disablingSelectedM9SourcePurgesItemsAndResetsFilterImmediately() = runTest {
        val fixture = Fixture(
            initialSettings = AppSettings(
                discoveryStorefront = "US",
                enabledSources = listOf(BookSource.AKNINGA.name),
            ),
            iaManifestAvailable = false,
        )
        val akniga = book("release-akniga", source = BookSource.AKNINGA)
        fixture.discovery.handler = { DiscoveryResults(books = listOf(akniga)) }
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        viewModel.ensureModuleStarted("new_releases")
        advanceUntilIdle()
        viewModel.selectNewReleasesSourceFilter(BookSource.AKNINGA)
        advanceUntilIdle()
        assertEquals(listOf(akniga), viewModel.uiState.value.newReleasesItems)
        val queryCount = fixture.discovery.queries.size

        fixture.settings.setSourceEnabled(BookSource.AKNINGA.name, false)
        runCurrent()
        assertNull(viewModel.uiState.value.newReleasesSourceFilter)
        assertTrue(viewModel.uiState.value.newReleasesItems.isEmpty())
        assertTrue(viewModel.uiState.value.newReleasesAvailableSources.isEmpty())
        advanceUntilIdle()
        assertEquals(queryCount, fixture.discovery.queries.size)
    }

    @Test
    fun coldStartGenreUsesOnlyEnabledMappedSourcesWithoutStartingPools() = runTest {
        val fixture = Fixture(initialSettings = AppSettings(discoveryStorefront = "US"))
        val fantasy = book("fantasy-default")
        fixture.discovery.handler = { DiscoveryResults(books = listOf(fantasy)) }

        val viewModel = fixture.viewModel()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("fantasy_scifi", state.activeInterestGenreId)
        assertTrue(state.isColdStartInterest)
        assertEquals(listOf(BookSource.LIBRIVOX, BookSource.AKNINGA), state.activeGenreSources)
        assertEquals(listOf(fantasy), state.genreItems)
        assertTrue(state.genreLoadedOnce)
        assertTrue(genreModuleVisibleFor(state))
        val query = fixture.discovery.streamQueries.single()
        assertEquals(listOf("fantasy_scifi"), query.canonicalGenreIds)
        assertEquals(listOf(BookSource.LIBRIVOX, BookSource.AKNINGA), query.sources)
        assertFalse(query.includeEntities)
        assertTrue(fixture.charts.nativeCalls.isEmpty())
        assertTrue(fixture.charts.ratingsCalls.isEmpty())
        assertTrue(fixture.books.popularCalls.isEmpty())

        viewModel.ensureModuleStarted("genre")
        viewModel.ensureModuleStarted("genre")
        advanceUntilIdle()
        assertEquals(1, fixture.discovery.streamQueries.size)
    }

    @Test
    fun coldStartEmptyFantasyFallsBackToClassicsWithMatchingItemsAndScope() = runTest {
        val fixture = Fixture(initialSettings = AppSettings(discoveryStorefront = "US"))
        val classics = book("classic-fallback", source = BookSource.AKNINGA)
        fixture.discovery.handler = { query ->
            when (query.canonicalGenreIds.single()) {
                "fantasy_scifi" -> DiscoveryResults()
                "classics" -> DiscoveryResults(books = listOf(classics))
                else -> error("Unexpected genre query: ${query.canonicalGenreIds}")
            }
        }

        val viewModel = fixture.viewModel()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("classics", state.activeInterestGenreId)
        assertEquals(listOf(classics), state.genreItems)
        assertEquals(listOf(BookSource.AKNINGA), state.activeGenreSources)
        assertTrue(state.isColdStartInterest)
        assertTrue(state.genreLoadedOnce)
        assertTrue(genreModuleVisibleFor(state))
        assertEquals(
            listOf("fantasy_scifi", "classics"),
            fixture.discovery.streamQueries.map { it.canonicalGenreIds.single() },
        )
    }

    @Test
    fun cancelledColdFallbackCannotOverwriteNewlySavedGenre() = runTest {
        val fixture = Fixture(initialSettings = AppSettings(discoveryStorefront = "US"))
        val classicsGate = CompletableDeferred<Unit>()
        val classic = book("late-classic", source = BookSource.AKNINGA)
        val horror = book("saved-horror", source = BookSource.AKNINGA)
        fixture.discovery.handler = { query ->
            when (query.canonicalGenreIds.single()) {
                "fantasy_scifi" -> DiscoveryResults()
                "classics" -> {
                    classicsGate.await()
                    DiscoveryResults(books = listOf(classic))
                }
                "horror_mystery" -> DiscoveryResults(books = listOf(horror))
                else -> error("Unexpected genre query: ${query.canonicalGenreIds}")
            }
        }
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        assertEquals(2, fixture.discovery.streamQueries.size)

        viewModel.saveInterests(listOf("horror_mystery"), emptyList())
        advanceUntilIdle()
        assertEquals("horror_mystery", viewModel.uiState.value.activeInterestGenreId)
        assertEquals(listOf(horror), viewModel.uiState.value.genreItems)

        classicsGate.complete(Unit)
        advanceUntilIdle()
        assertEquals("horror_mystery", viewModel.uiState.value.activeInterestGenreId)
        assertEquals(listOf(horror), viewModel.uiState.value.genreItems)
        assertEquals(
            listOf(BookSource.AKNINGA),
            viewModel.uiState.value.activeGenreSources,
        )
    }

    @Test
    fun saveInterestsRunsOneNewGenreStreamAndLeavesPoolCountersUnchanged() = runTest {
        val fixture = Fixture(
            initialSettings = AppSettings(
                discoveryStorefront = "US",
                discoveryInterestGenreIds = listOf("fantasy_scifi"),
            ),
        )
        fixture.discovery.handler = { query ->
            val id = query.canonicalGenreIds.singleOrNull() ?: "pool"
            DiscoveryResults(books = listOf(book("book-$id", source = query.sources.first())))
        }
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        viewModel.ensureModuleStarted("pools")
        advanceUntilIdle()
        val nativeCalls = fixture.charts.nativeCalls.size
        val ratingsCalls = fixture.charts.ratingsCalls.size
        val popularCalls = fixture.books.popularCalls.size
        fixture.discovery.streamQueries.clear()
        val ids = DiscoveryGenres.ALL.map { it.id }
            .filter { it != "fantasy_scifi" }
            .take(2)
        viewModel.openInterestSheet()
        assertTrue(viewModel.uiState.value.interestSheetOpen)

        viewModel.saveInterests(ids, emptyList())
        advanceUntilIdle()

        val settings = fixture.settings.state.value
        val state = viewModel.uiState.value
        assertEquals(ids, settings.discoveryInterestGenreIds)
        assertTrue(settings.discoveryInterestSetupDone)
        assertEquals(ids, state.interestGenreIds)
        assertFalse(state.isColdStartInterest)
        assertFalse(state.interestSheetOpen)
        assertEquals(ids.first(), state.activeInterestGenreId)
        val query = fixture.discovery.streamQueries.single()
        assertEquals(listOf(ids.first()), query.canonicalGenreIds)
        assertEquals(nativeCalls, fixture.charts.nativeCalls.size)
        assertEquals(ratingsCalls, fixture.charts.ratingsCalls.size)
        assertEquals(popularCalls, fixture.books.popularCalls.size)
    }

    @Test
    fun savedGenreSelectionLoadsOnceAndSheetDismissalDoesNotSave() = runTest {
        val saved = listOf("fantasy_scifi", "history")
        val fixture = Fixture(
            initialSettings = AppSettings(
                discoveryStorefront = "US",
                discoveryInterestGenreIds = saved,
            ),
        )
        fixture.discovery.handler = { query ->
            val id = query.canonicalGenreIds.single()
            DiscoveryResults(books = listOf(book("book-$id", source = query.sources.first())))
        }
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        assertEquals(saved, viewModel.uiState.value.interestGenreIds)
        fixture.discovery.streamQueries.clear()

        viewModel.selectInterestGenre("classics")
        advanceUntilIdle()
        assertTrue(fixture.discovery.streamQueries.isEmpty())
        viewModel.selectInterestGenre("history")
        viewModel.selectInterestGenre("history")
        advanceUntilIdle()
        assertEquals("history", viewModel.uiState.value.activeInterestGenreId)
        assertEquals(listOf("history"), fixture.discovery.streamQueries.single().canonicalGenreIds)

        viewModel.openInterestSheet()
        assertTrue(viewModel.uiState.value.interestSheetOpen)
        viewModel.dismissInterestSheet()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.interestSheetOpen)
        assertEquals(saved, fixture.settings.state.value.discoveryInterestGenreIds)
        assertFalse(fixture.settings.state.value.discoveryInterestSetupDone)
        assertEquals(1, fixture.discovery.streamQueries.size)
    }

    @Test
    fun disablingGenreSourcePurgesItsItemsAndReloadsOnlyRemainingScope() = runTest {
        val fixture = Fixture(
            initialSettings = AppSettings(
                discoveryStorefront = "US",
                discoverySourceMode = DiscoverySourceMode.EXPLICIT,
                enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.AKNINGA.name),
                discoveryInterestGenreIds = listOf("fantasy_scifi"),
            ),
        )
        fixture.discovery.handler = { query ->
            DiscoveryResults(
                books = query.sources.map { source -> book("fantasy-$source", source = source) },
            )
        }
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        assertEquals(setOf(BookSource.LIBRIVOX, BookSource.AKNINGA), viewModel.uiState.value.genreItems.map { it.source }.toSet())

        fixture.settings.setSourceEnabled(BookSource.AKNINGA.name, false)
        runCurrent()
        assertTrue(viewModel.uiState.value.genreItems.none { it.source == BookSource.AKNINGA })
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf(BookSource.LIBRIVOX), state.activeGenreSources)
        assertEquals(listOf(BookSource.LIBRIVOX), fixture.discovery.streamQueries.last().sources)
        assertTrue(state.genreItems.none { it.source == BookSource.AKNINGA })
        assertTrue(genreModuleVisibleFor(state))
    }

    @Test
    fun disablingEveryMappedSourceHidesGenreWithoutAnEmptyScopeQuery() = runTest {
        val fixture = Fixture(
            initialSettings = AppSettings(
                discoveryStorefront = "US",
                discoverySourceMode = DiscoverySourceMode.EXPLICIT,
                enabledSources = listOf(BookSource.AKNINGA.name),
                discoveryInterestGenreIds = listOf("classics"),
            ),
        )
        fixture.discovery.handler = {
            DiscoveryResults(books = listOf(book("classic", source = BookSource.AKNINGA)))
        }
        val viewModel = fixture.viewModel()
        advanceUntilIdle()
        assertEquals(1, fixture.discovery.streamQueries.size)
        assertTrue(genreModuleVisibleFor(viewModel.uiState.value))

        fixture.settings.setSourceEnabled(BookSource.AKNINGA.name, false)
        runCurrent()
        assertTrue(viewModel.uiState.value.activeGenreSources.isEmpty())
        assertTrue(viewModel.uiState.value.genreItems.isEmpty())
        assertTrue(viewModel.uiState.value.genreLoadedOnce)
        assertFalse(genreModuleVisibleFor(viewModel.uiState.value))
        advanceUntilIdle()
        assertEquals(1, fixture.discovery.streamQueries.size)
    }

    @Test
    fun genreVisibilityStaysPresentDuringInitialLoadAndHidesAfterResolvedEmpty() {
        val loading = DiscoverFeedUiState(
            enabledSources = listOf(BookSource.LIBRIVOX),
            activeGenreSources = listOf(BookSource.LIBRIVOX),
        )
        assertTrue(genreModuleVisibleFor(loading))
        assertFalse(genreModuleVisibleFor(loading.copy(genreLoadedOnce = true)))
        assertTrue(
            genreModuleVisibleFor(
                loading.copy(genreLoadedOnce = true, genreItems = listOf(book("loaded"))),
            ),
        )
        assertFalse(
            genreModuleVisibleFor(
                loading.copy(enabledSources = listOf(BookSource.INTERNET_ARCHIVE)),
            ),
        )
    }

    @Test
    fun pureSelectorsCoverDatesMosaicsTabsAndNewReleaseAvailability() {
        val datedSources = listOf(BookSource.ABS_SERVER, BookSource.INTERNET_ARCHIVE, BookSource.KNIGAVUHE)
        datedSources.forEach { source ->
            assertEquals(123L, newReleaseDateMs(book("dated-$source", source, addedAt = 123L)))
            assertNull(newReleaseDateMs(book("zero-$source", source, addedAt = 0L)))
        }
        listOf(BookSource.LIBRIVOX, BookSource.AKNINGA).forEach { source ->
            assertNull(newReleaseDateMs(book("undated-$source", source, addedAt = 123L)))
        }

        val everySource = listOf(
            BookSource.LIBRIVOX,
            BookSource.AKNINGA,
            BookSource.INTERNET_ARCHIVE,
            BookSource.ABS_SERVER,
            BookSource.KNIGAVUHE,
            BookSource.LITRES,
            BookSource.YANDEX_BOOKS,
            BookSource.LIBRO_FM,
            BookSource.YOUTUBE,
        )
        assertEquals(
            listOf(
                BookSource.LIBRIVOX,
                BookSource.AKNINGA,
                BookSource.INTERNET_ARCHIVE,
                BookSource.ABS_SERVER,
                BookSource.KNIGAVUHE,
            ),
            computeNewReleaseAvailableSources(everySource, absConfigured = true, iaHasManifest = true),
        )
        assertEquals(
            listOf(BookSource.LIBRIVOX, BookSource.AKNINGA, BookSource.KNIGAVUHE),
            computeNewReleaseAvailableSources(everySource, absConfigured = false, iaHasManifest = false),
        )

        val classics = listOf(
            book("c1", source = BookSource.AKNINGA, coverUrl = "https://example.com/shared.jpg"),
            book("c2", source = BookSource.AKNINGA, coverUrl = "https://example.com/c2.jpg"),
            book("c3", source = BookSource.AKNINGA, coverUrl = "https://example.com/shared.jpg"),
        )
        val apple = listOf(
            listing("p1", coverUrl = "https://example.com/apple.jpg"),
            listing("p2", coverUrl = "https://example.com/apple.jpg"),
            listing("p3", coverUrl = "https://example.com/apple-3.jpg"),
        )
        val audible = listOf(
            chartRow(
                listing = listing(
                    "a1",
                    ExternalProviderId.AUDIBLE,
                    coverUrl = "https://example.com/audible.jpg",
                ),
            ),
            chartRow(
                id = "a2",
                measure = PopularRanking.Measure.AUDIBLE_TOP_RATED,
                listing = listing(
                    "a2",
                    ExternalProviderId.AUDIBLE,
                    coverUrl = "https://example.com/audible-2.jpg",
                ),
            ),
        )
        val specs = mosaicSpecsForPools(
            classicsPool = classics,
            applePool = apple,
            audiblePool = audible,
            chartsEnabled = true,
            openClassicsSources = listOf(BookSource.AKNINGA, BookSource.KNIGAVUHE),
        )
        assertEquals(listOf("classics", "apple", "audible"), specs.map { it.key })
        assertEquals(2, specs[0].coverUrls.size)
        assertEquals(specs[0].coverUrls.distinct(), specs[0].coverUrls)
        assertEquals(
            MosaicTarget.CanonicalGenre(
                "classics",
                listOf(BookSource.AKNINGA, BookSource.KNIGAVUHE),
            ),
            specs[0].target,
        )
        assertEquals(R.string.genre_classics, specs[0].titleRes)
        assertEquals(2, specs[1].coverUrls.size)
        assertEquals(2, specs[2].coverUrls.size)
        assertEquals(specs[2].coverUrls.distinct(), specs[2].coverUrls)
        assertEquals(MosaicTarget.SourceChart(ShelfSource.AUDIBLE, ShelfMeasure.POPULAR), specs[2].target)
        assertFalse(
            mosaicSpecsForPools(classics, apple, audible, false, listOf(BookSource.AKNINGA))
                .any { it.key == "audible" },
        )
        assertTrue(
            mosaicSpecsForPools(classics.take(1), apple, audible, true, listOf(BookSource.AKNINGA))
                .none { it.key == "classics" },
        )

        assertEquals(
            listOf(ShelfSource.AUDIBLE, ShelfSource.APPLE, ShelfSource.LITRES),
            chartGlanceTabs(chartsEnabled = true, litresEnabled = true),
        )
        assertEquals(listOf(ShelfSource.APPLE), chartGlanceTabs(false, false))
        assertEquals(ShelfSource.APPLE, effectiveGlanceTab(ShelfSource.LITRES, listOf(ShelfSource.APPLE)))
        val best = chartRow("best")
        val top = chartRow("top", PopularRanking.Measure.AUDIBLE_TOP_RATED, 4)
        val audibleItems = chartGlanceItems(
            DiscoverFeedUiState(
                audiblePool = listOf(best, top),
                selectedGlanceTab = ShelfSource.AUDIBLE,
                effectiveGlanceTab = ShelfSource.AUDIBLE,
            ),
        )
        assertEquals(listOf("best"), audibleItems.map { (it as SourceShelfItem.External).listing.listingId })
        assertEquals("AUDIBLE_BESTSELLERS", (audibleItems.single() as SourceShelfItem.External).detailMeasure)
        val appleItems = chartGlanceItems(
            DiscoverFeedUiState(
                applePool = apple,
                selectedGlanceTab = ShelfSource.APPLE,
                effectiveGlanceTab = ShelfSource.APPLE,
            ),
        )
        assertTrue(appleItems.all { it is SourceShelfItem.External && it.detailMeasure == "RATING" })
        assertEquals(listOf(1, 2, 3), appleItems.map { (it as SourceShelfItem.External).detailRank })
    }

    @Test
    fun genreSpotlightBooksReceiveBoundedWorkRatingsWhenUnratedLocally() = runTest {
        val libriBook = book("lv-frank", BookSource.LIBRIVOX, title = "Frankenstein", author = "Mary Shelley")
        val fixture = Fixture(initialSettings = AppSettings(discoveryStorefront = "US", discoveryInterestGenreIds = listOf("fantasy_scifi")))
        fixture.discovery.handler = { DiscoveryResults(books = listOf(libriBook)) }
        val lookup = object : org.readaloud.app.data.repository.LiveRatingLookup {
            override suspend fun audibleRatingsByAsins(storefront: String, asins: List<String>) = emptyList<org.readaloud.app.domain.model.SourceRatingEntry>()
            override suspend fun litresRatingById(id: Long) = null
            override suspend fun audibleWorkRatingByTitle(title: String, author: String?, storefront: String) =
                org.readaloud.app.domain.model.SourceRatingEntry(
                    providerId = "AUDIBLE", storefront = "US", label = "Audible US",
                    rating = org.readaloud.app.domain.model.AttributedRating("Audible", 4.6, 5.0, 1500, org.readaloud.app.domain.model.RatingScope.WORK),
                    title = "Frankenstein", author = "Mary Shelley", language = "en",
                    listingId = "B00FRANK01", detailUrl = "https://www.audible.com/pd/B00FRANK01",
                )
        }
        val viewModel = fixture.viewModel(liveRatingLookup = lookup)
        viewModel.ensureModuleStarted("genre")
        advanceUntilIdle()
        val resolved = viewModel.uiState.value.ratingIndex.resolveBook(libriBook)
        org.junit.Assert.assertNotNull("expected enriched book rating on M2 item", resolved)
        org.junit.Assert.assertEquals(org.readaloud.app.domain.model.RatingScope.WORK, resolved!!.scope)
    }
}
