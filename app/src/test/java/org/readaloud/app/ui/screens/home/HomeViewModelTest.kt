// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.home

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.repository.SeriesCrossResolver
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.DownloadDestination
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.EntitySearchResults
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.NarrationPreference
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.model.SavedSearch
import org.readaloud.app.domain.model.ShelfType
import org.readaloud.app.domain.model.SavedSearchQuery
import org.readaloud.app.domain.model.SeriesPartner
import org.readaloud.app.domain.model.TrackedSeries
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.model.WorkState
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SavedSearchRepository
import org.readaloud.app.domain.repository.SeriesRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.domain.model.SeriesBookEntry
import java.io.IOException

/**
 * JVM HomeViewModel tests (F7.10 review, minor 12): the feed guard never
 * leaves the loading flag stuck when settings change and revert mid-fetch,
 * and a pinned-lane Retry keeps the other lanes' state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {

    // --- Minimal fakes (the ViewModel is Context-free since the review) ---

    private class StubPlaybackRepository : PlaybackRepository {
        val continueItemsState =
            MutableStateFlow<List<org.readaloud.app.domain.model.ContinueItem>>(emptyList())
        val positionsState = MutableStateFlow<List<PlaybackPosition>>(emptyList())

        override fun observePosition(bookId: String, source: BookSource): Flow<PlaybackPosition?> =
            kotlinx.coroutines.flow.flowOf(null)
        override suspend fun getPosition(bookId: String, source: BookSource): PlaybackPosition? = null
        override suspend fun savePosition(position: PlaybackPosition) = Unit
        override suspend fun clearPosition(bookId: String, source: BookSource) = Unit
        override suspend fun getMostRecentPosition(): PlaybackPosition? =
            positionsState.value.maxByOrNull { it.updatedAt }
        override fun observeAllPositions(): Flow<List<PlaybackPosition>> = positionsState
        override fun observeContinueListening(includeFinished: Boolean): Flow<List<org.readaloud.app.domain.model.ContinueItem>> =
            continueItemsState
        override suspend fun removeFromContinue(bookId: String, source: BookSource) = Unit
        override suspend fun restoreFromContinue(bookId: String, source: BookSource) = Unit
        override suspend fun permanentlyDelete(bookId: String, source: BookSource) = Unit
        override fun observeTrashed(): Flow<List<PlaybackPosition>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override fun observeTrashedContinue(): Flow<List<org.readaloud.app.domain.model.ContinueItem>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun getMostRecentActivePosition(): PlaybackPosition? = null
        override suspend fun touchLastPlayed(bookId: String, source: BookSource) = Unit
    }

    private class StubFollowRepository : FollowRepository {
        val follows = MutableStateFlow<List<Follow>>(emptyList())
        override fun observeFollows(): Flow<List<Follow>> = follows
        override fun observeFollows(type: FollowEntityType): Flow<List<Follow>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun isFollowing(type: FollowEntityType, source: BookSource, externalId: String): Boolean =
            false
        override suspend fun follow(
            type: FollowEntityType,
            source: BookSource,
            externalId: String,
            displayName: String,
        ) = Unit
        override suspend fun unfollow(type: FollowEntityType, source: BookSource, externalId: String) = Unit
        override suspend fun setPartner(
            type: FollowEntityType,
            source: BookSource,
            externalId: String,
            partner: SeriesPartner?,
        ) {
            // The REAL fake's semantics: the persisted partner lands on the
            // follow, so the follows flow re-emits (a NEW list instance) -
            // exactly the mid-fetch emission major 2 guards against.
            follows.update { current ->
                current.map { follow ->
                    if (follow.type == type && follow.source == source && follow.externalId == externalId) {
                        follow.copy(partner = partner)
                    } else {
                        follow
                    }
                }
            }
        }
    }

    private class StubSeriesRepository : SeriesRepository {
        override fun observeSeries(): Flow<List<TrackedSeries>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun get(id: String): TrackedSeries? = null
        override suspend fun upsertSeries(series: TrackedSeries) = Unit
        override suspend fun deleteSeries(id: String) = Unit
        override fun observeBooks(seriesId: String): Flow<List<SeriesBookEntry>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun replaceBooks(seriesId: String, entries: List<SeriesBookEntry>) = Unit
        override suspend fun upsertBook(entry: SeriesBookEntry) = Unit
        override suspend fun bookEntry(seriesId: String, bookId: String, bookSource: String): SeriesBookEntry? =
            null
        override fun observeWorkStates(): Flow<List<WorkState>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun getWorkState(workKey: String): WorkState? = null
        override suspend fun clearWorkRead(workKey: String) = Unit
        override suspend fun setWorkRead(workKey: String, read: Boolean) = Unit
    }

    private class StubSettingsRepository : SettingsRepository {
        val state = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = state
        override suspend fun setEnabledSources(sources: List<String>) {
            state.update { it.copy(enabledSources = sources) }
        }
        override suspend fun setBrowseSort(sort: BrowseSort) = Unit
        override suspend fun setPlaybackSpeed(speed: Float) = Unit
        override suspend fun setSkipIntervalSeconds(seconds: Int) = Unit
        override suspend fun setCacheLimitBytes(bytes: Long) = Unit
        override suspend fun setAutoCleanup(enabled: Boolean) = Unit
        override suspend fun setAbsLibraryId(id: String) = Unit
        override suspend fun setAbsFolderId(id: String) = Unit
        override suspend fun setAbsWifiOnly(enabled: Boolean) = Unit
        override suspend fun setDownloadDestination(destination: DownloadDestination) = Unit
        override suspend fun setRememberDownloadDestination(remember: Boolean) = Unit
        override suspend fun setPreferredLanguages(languages: List<String>) {
            state.update { it.copy(preferredLanguages = languages) }
        }
        override suspend fun setNarrationPreference(preference: NarrationPreference) = Unit
        override suspend fun setDiscoveryInterestGenreIds(ids: List<String>) = Unit
        override suspend fun saveDiscoveryInterests(
            ids: List<String>,
            favourites: List<org.readaloud.app.domain.model.DiscoveryFavourite>,
        ) = Unit
        override suspend fun setDiscoveryInterestSetupDone(done: Boolean) = Unit
        override suspend fun setIncludeExternalInRecommendations(enabled: Boolean) = Unit
        override suspend fun setSearchProvider(provider: org.readaloud.app.domain.model.ExternalProviderId, enabled: Boolean) = error("unused")
        override suspend fun setSearchExternalServices(enabled: Boolean) = Unit
        override suspend fun setExternalSearchDisclosureSeen(seen: Boolean) = Unit
        override suspend fun setDiscoveryStorefront(storefront: String) = Unit
        override suspend fun setSkippedSeriesIds(ids: List<String>) = Unit
        override suspend fun addDismissedRecommendation(key: String) = Unit
        override suspend fun removeDismissedRecommendation(key: String) = Unit
        override suspend fun restoreShelfDefaults() = Unit
        override suspend fun setEnrichmentEnabled(enabled: Boolean) = Unit
        override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) = Unit
        override suspend fun setShelfHidden(typeName: String, visible: Boolean) = Unit
        override suspend fun setSourceEnabled(sourceName: String, enabled: Boolean) = Unit
        override suspend fun addSkippedSeriesId(id: String) = Unit
        override suspend fun removeSkippedSeriesId(id: String) = Unit
        override suspend fun addPreferredLanguage(tag: String) = Unit
        override suspend fun removePreferredLanguage(tag: String) = Unit
        override suspend fun clearPreferredLanguages() = Unit
        override suspend fun clearHiddenShelves() = Unit
        override suspend fun moveSourcePriority(category: ListeningCategory, source: BookSource?, by: Int) = error("unused")

        override suspend fun moveShelf(typeName: String, up: Boolean) = Unit
        override suspend fun setUpdateTypeMuted(typeName: String, muted: Boolean) = Unit
        override suspend fun setAbsLibrarySelection(libraryId: String, folderId: String) = Unit
        override suspend fun clearAbsConnection() = Unit
        override suspend fun setShelfOrder(types: List<String>) = Unit
        override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) = Unit
        override suspend fun setMutedUpdateTypes(types: List<String>) = Unit
        override suspend fun setUpdateDigest(digest: UpdateDigest) = Unit
        override suspend fun lastDigestAt(): Long? = null
        override suspend fun setLastDigestAt(epochMs: Long) = Unit
    }

    private class StubSavedSearchRepository : SavedSearchRepository {
        val saved = MutableStateFlow<List<SavedSearch>>(emptyList())
        private var counter = 0
        override fun observeSavedSearches(): Flow<List<SavedSearch>> = saved
        override fun observePinned(): Flow<List<SavedSearch>> =
            saved.map { list -> list.filter { it.pinnedToHome } }

        override suspend fun get(id: String): SavedSearch? = saved.value.firstOrNull { it.id == id }
        override suspend fun save(name: String, query: SavedSearchQuery): SavedSearch {
            val entry = SavedSearch(
                id = "saved-${++counter}",
                name = name,
                query = query,
                createdAt = 0L,
            )
            saved.update { it + entry }
            return entry
        }
        override suspend fun update(saved: SavedSearch) {
            this.saved.update { current -> current.map { if (it.id == saved.id) saved else it } }
        }
        override suspend fun delete(id: String) = Unit
        override suspend fun setPinned(id: String, pinned: Boolean) {
            saved.update { current -> current.map { if (it.id == id) it.copy(pinnedToHome = pinned) else it } }
        }
    }

    private class StubEntitySearchRepository : EntitySearchRepository {
        /** Sources whose booksFor serves [seriesBooks]; entity search on. */
        var supported: Set<BookSource> = emptySet()

        /** Listing per source (F8.5 tests); KNIGAVUHE/ABS series targets. */
        var seriesBooks: Map<BookSource, List<Book>> = emptyMap()

        /** Every booksFor target, in order - the "no network" probe. */
        val booksForCalls = mutableListOf<EntityRefTarget>()

        /** Sources whose booksFor suspends forever (mid-fetch scenarios). */
        var hangSources: Set<BookSource> = emptySet()

        /** Sources whose booksFor throws (failed-lane scenarios). */
        var throwSources: Set<BookSource> = emptySet()

        override fun supports(source: BookSource): Boolean = source in supported
        override suspend fun search(query: String, source: BookSource): EntitySearchResults =
            EntitySearchResults()

        override suspend fun booksFor(target: EntityRefTarget): org.readaloud.app.domain.model.EntityBooksPage {
            booksForCalls.add(target)
            if (target.source in hangSources) awaitCancellation()
            if (target.source in throwSources) throw IOException("listing failed")
            return org.readaloud.app.domain.model.EntityBooksPage(
                books = seriesBooks[target.source].orEmpty(),
            )
        }
        override suspend fun genreSuggestions(source: BookSource): List<String> = emptyList()
    }

    private class StubDiscoveryRepository : DiscoveryRepository {
        val searchCalls = mutableListOf<DiscoveryQuery>()

        /** The next search suspends forever. */
        var hangNext = false

        /** Texts whose search throws - drives the pinned-lane error state. */
        val failOnText = mutableSetOf<String>()
        var results = DiscoveryResults(books = listOf(Book(id = "hit", source = BookSource.LIBRIVOX, title = "Hit", author = "A")))

        override suspend fun search(query: DiscoveryQuery): DiscoveryResults {
            searchCalls.add(query)
            if (hangNext) {
                hangNext = false
                awaitCancellation()
            }
            if (query.text in failOnText) throw IOException("lane failed")
            return results
        }

        override suspend fun enabledSources(): List<BookSource> = listOf(BookSource.LIBRIVOX)
    }

    private class StubBookRepository : BookRepository {
        val popularFreeFeedCalls = mutableListOf<Pair<BookSource, Int>>()
        var popularFreeFeedBooks: Map<BookSource, List<Book>> = emptyMap()
        var throwOnPopularFreeFeed: Boolean = false
        var popularFreeFeedGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

        override suspend fun getPopularFreeFeed(source: BookSource, page: Int): org.readaloud.app.domain.model.SourcePage {
            popularFreeFeedCalls += source to page
            popularFreeFeedGate?.await()
            if (throwOnPopularFreeFeed) throw IOException("scripted popular feed outage")
            return org.readaloud.app.domain.model.SourcePage(books = popularFreeFeedBooks[source].orEmpty())
        }

        override suspend fun search(query: org.readaloud.app.domain.model.SearchQuery): org.readaloud.app.domain.model.SourcePage =
            org.readaloud.app.domain.model.SourcePage(books = emptyList())
        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails =
            error("unused")
        override suspend fun getNewReleases(
            source: BookSource,
            page: Int,
            languageOverride: List<String>?,
        ): org.readaloud.app.domain.model.SourcePage =
            org.readaloud.app.domain.model.SourcePage(books = emptyList())
        override fun getBookmarks(): Flow<List<Book>> = kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun setBookmarked(book: Book, isBookmarked: Boolean) = Unit
        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? = null
        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? = null
    }

    private val playbackRepository = StubPlaybackRepository()
    private val settingsRepository = StubSettingsRepository()
    private val followRepository = StubFollowRepository()
    private val seriesRepository = StubSeriesRepository()
    private val entitySearchRepository = StubEntitySearchRepository()
    private val savedSearchRepository = StubSavedSearchRepository()
    private val discoveryRepository = StubDiscoveryRepository()
    private val bookRepository = StubBookRepository()

    private fun createViewModel(): HomeViewModel {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val resolver = SeriesCrossResolver(
            org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper(
                org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient(okhttp3.OkHttpClient()),
                json,
            ),
            org.readaloud.app.data.remote.akniga.AknigaScraper(
                org.readaloud.app.data.remote.akniga.AknigaHttpClient(
                    org.readaloud.app.data.remote.akniga.AknigaCrypto(),
                    json,
                    okhttp3.OkHttpClient(),
                ),
                json,
            ),
            followRepository,
            settingsRepository,
        )
        return HomeViewModel(
            playbackRepository = playbackRepository,
            settingsRepository = settingsRepository,
            followRepository = followRepository,
            seriesRepository = seriesRepository,
            entitySearchRepository = entitySearchRepository,
            savedSearchRepository = savedSearchRepository,
            discoveryRepository = discoveryRepository,
            seriesCrossResolver = resolver,
            feedbackRepository = org.readaloud.app.testing.FakeRecommendationFeedbackRepository(),
            chartsLoader = chartsLoader,
            bookRepository = bookRepository,
        )
    }

    /** Scriptable chart loader: records storefront requests, fails on demand. */
    private class ScriptedChartsLoader : org.readaloud.app.domain.repository.ExternalChartsLoader {
        val requestedStorefronts = mutableListOf<String>()
        var failNext: Boolean = false
        var entries: List<org.readaloud.app.domain.model.PopularRanking.Ranked.ChartRanked> = emptyList()

        override suspend fun load(storefront: String): List<org.readaloud.app.domain.model.PopularRanking.Ranked.ChartRanked> {
            requestedStorefronts += storefront
            if (failNext) {
                failNext = false
                throw IllegalStateException("scripted chart outage")
            }
            return entries
        }

        fun reset() {
            requestedStorefronts.clear()
            failNext = false
            entries = emptyList()
        }
    }

    private val chartsLoader = ScriptedChartsLoader()

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /**
     * F7.10 review (minor 7): settings that change and revert while a fetch
     * is in flight leave the guard satisfied for the newest job - the early
     * return must clear the loading flag the superseded job had set.
     */
    @Test
    fun feedGuardClearsTheLoadingFlagOnARevertedChange() = runTest {
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        assertFalse(viewModel.uiState.value.newReleasesLoading)

        // A real change starts a fetch, which hangs in flight.
        discoveryRepository.hangNext = true
        settingsRepository.state.value = AppSettings(enabledSources = listOf("LIBRIVOX"))
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.newReleasesLoading)

        // The settings revert before the fetch lands: the newest job's guard
        // passes (the lane is already settled), and the flag must clear.
        settingsRepository.state.value = AppSettings()
        testScheduler.advanceUntilIdle()
        assertFalse(
            "the guard's early return clears the loading flag",
            viewModel.uiState.value.newReleasesLoading,
        )
    }

    /**
     * F7.10 review (minor 12): Retry reloads its own lane only - the other
     * pinned lanes keep their books and their settled state.
     */
    @Test
    fun pinnedRetryKeepsOtherLanes() = runTest {
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        discoveryRepository.failOnText.add("alpha")
        val alpha = savedSearchRepository.save("Alpha", SavedSearchQuery(text = "alpha"))
        val beta = savedSearchRepository.save("Beta", SavedSearchQuery(text = "beta"))
        savedSearchRepository.setPinned(alpha.id, pinned = true)
        savedSearchRepository.setPinned(beta.id, pinned = true)
        testScheduler.advanceUntilIdle()

        // Alpha's lane errored; Beta's lane settled with the fake hit book.
        val alphaId = savedSearchRepository.saved.value.first { it.name == "Alpha" }.id
        val betaId = savedSearchRepository.saved.value.first { it.name == "Beta" }.id
        val alphaRow = viewModel.uiState.value.pinnedShelves.first { it.search.id == alphaId }
        val betaRowBefore = viewModel.uiState.value.pinnedShelves.first { it.search.id == betaId }
        assertTrue(alphaRow.error)
        assertFalse(betaRowBefore.error)
        assertEquals(1, betaRowBefore.books.size)

        // Retry alpha; the failure is cleared first so the rerun succeeds.
        discoveryRepository.failOnText.clear()
        viewModel.retrySavedSearch(alphaId)
        testScheduler.advanceUntilIdle()

        val alphaAfter = viewModel.uiState.value.pinnedShelves.first { it.search.id == alphaId }
        val betaAfter = viewModel.uiState.value.pinnedShelves.first { it.search.id == betaId }
        assertFalse(alphaAfter.error)
        assertEquals(1, alphaAfter.books.size)
        // Beta untouched by the retry.
        assertEquals(betaRowBefore.books, betaAfter.books)
        assertFalse(betaAfter.loading)
        assertFalse(betaAfter.error)
    }

    /**
     * Review (F7 re-check b, the field hoisting): with an EAGER main
     * dispatcher the init-time collectors run DURING construction, exactly
     * like the app's `Dispatchers.Main.immediate`. The first feed load has
     * filled the change markers (`lastFeedSources` and friends), so an
     * unrelated settings emission must NOT reload the feed. If the marker
     * fields dropped back below `init`, their initializers would erase them
     * after the collectors ran and the feed would reload on every emission -
     * this test pins that regression.
     */
    @Test
    fun unrelatedSettingsChangeDoesNotReloadTheFeed() {
        val main = UnconfinedTestDispatcher()
        runTest(main) {
            Dispatchers.setMain(main)
            val viewModel = createViewModel()
            val loadsAfterInit = discoveryRepository.searchCalls.size
            assertTrue("the initial feed load must have run eagerly", loadsAfterInit >= 1)

            // A settings write the feed does not depend on: no reload.
            settingsRepository.state.value = settingsRepository.state.value.copy(playbackSpeed = 1.5f)
            testScheduler.advanceUntilIdle()
            assertEquals(
                "the feed reloaded although nothing it depends on changed",
                loadsAfterInit,
                discoveryRepository.searchCalls.size,
            )
        }
    }

    // --- Continue Your Series (F8.5/H25, B5, B6) ---

    private fun kvFollow() = Follow(
        id = "SERIES:KNIGAVUHE:kh",
        type = FollowEntityType.SERIES,
        source = BookSource.KNIGAVUHE,
        externalId = "kh",
        displayName = "Химеролог",
        followedAt = 1L,
        // The persisted partner keeps the resolver off the network in this
        // JVM test (its probe path is covered by SeriesCrossResolverTest).
        partner = SeriesPartner(BookSource.AKNINGA, "Химеролог", "Химеролог", 1L),
    )

    private fun seedSeriesLane() {
        entitySearchRepository.supported = setOf(BookSource.KNIGAVUHE, BookSource.AKNINGA)
        entitySearchRepository.seriesBooks = mapOf(
            BookSource.KNIGAVUHE to listOf(
                Book("kv1", BookSource.KNIGAVUHE, "Книга 1", "Сапфир", seriesPosition = "1."),
                Book("kv2", BookSource.KNIGAVUHE, "Книга 2", "Сапфир", seriesPosition = "2."),
            ),
            BookSource.AKNINGA to listOf(
                Book("ak1", BookSource.AKNINGA, "Ак книга", "Сапфир"),
            ),
        )
    }

    @Test
    fun aFinishedRecordingActivatesItsOwnSeriesWithoutCreatingAFollow() = runTest {
        val first = Book("one", BookSource.LIBRIVOX, "One", "Author", seriesName = "Series",
            seriesId = "series-one", seriesPosition = "1")
        val second = first.copy(id = "two", title = "Two", seriesPosition = "2")
        entitySearchRepository.supported = setOf(BookSource.LIBRIVOX)
        entitySearchRepository.seriesBooks = mapOf(BookSource.LIBRIVOX to listOf(first, second))
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.continueSeries.isEmpty())
        playbackRepository.continueItemsState.value = listOf(
            org.readaloud.app.domain.model.ContinueItem(
                first, PlaybackPosition(first.id, first.source, "chapter", 60_000, 1L),
                chapterIndex = 0, chapterCount = 1, progressFraction = 1f, isFinished = true,
            ),
        )
        testScheduler.advanceUntilIdle()
        assertEquals("two", viewModel.uiState.value.continueSeries.single().book.id)
        assertTrue(followRepository.follows.value.isEmpty())
    }

    @Test
    fun positionSavesReplanWithoutRefetchingTheListings() = runTest {
        // F8.5 (B5): a position save re-plans from the CACHED candidates -
        // no listing refetch - and an unfinished current book hides its
        // series; clearing it brings the row back, still without a refetch.
        seedSeriesLane()
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()
        // Own + partner listing fetched exactly once.
        assertEquals(2, entitySearchRepository.booksForCalls.size)
        assertEquals("kv1", viewModel.uiState.value.continueSeries.single().book.id)

        // The listener starts kv1 (unfinished): the row hides, no refetch.
        playbackRepository.positionsState.value = listOf(
            PlaybackPosition("kv1", BookSource.KNIGAVUHE, "ch1", 1_000, 1L),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(2, entitySearchRepository.booksForCalls.size)
        assertTrue(viewModel.uiState.value.continueSeries.isEmpty())

        // The position clears: the row returns from the cache alone.
        playbackRepository.positionsState.value = emptyList()
        testScheduler.advanceUntilIdle()
        assertEquals(2, entitySearchRepository.booksForCalls.size)
        assertEquals("kv1", viewModel.uiState.value.continueSeries.single().book.id)
    }

    @Test
    fun retrySeriesLaneRefetchesTheListings() = runTest {
        seedSeriesLane()
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()
        assertEquals(2, entitySearchRepository.booksForCalls.size)

        // F8.5 (H25): the lane's Retry bypasses the cache and refetches.
        viewModel.onRetrySeriesLane()
        testScheduler.advanceUntilIdle()
        assertEquals(4, entitySearchRepository.booksForCalls.size)
        assertEquals("kv1", viewModel.uiState.value.continueSeries.single().book.id)
    }

    @Test
    fun aDifferentPartnerWorkWithTheSameNumberKeepsItsOwnOrder() = runTest {
        // The position alone does not identify the story.
        entitySearchRepository.supported = setOf(BookSource.KNIGAVUHE, BookSource.AKNINGA)
        entitySearchRepository.seriesBooks = mapOf(
            BookSource.KNIGAVUHE to listOf(
                Book("kv1", BookSource.KNIGAVUHE, "Книга 1", "Сапфир", seriesPosition = "1."),
                Book("kv2", BookSource.KNIGAVUHE, "Книга 2", "Сапфир", seriesPosition = "2."),
            ),
            BookSource.AKNINGA to listOf(
                Book("ak1", BookSource.AKNINGA, "Ак книга", "Сапфир", seriesPosition = "1."),
            ),
        )
        playbackRepository.continueItemsState.value = listOf(
            org.readaloud.app.domain.model.ContinueItem(
                book = Book("kv1", BookSource.KNIGAVUHE, "Книга 1", "Сапфир"),
                position = PlaybackPosition("kv1", BookSource.KNIGAVUHE, "ch1", 60_000, 1L),
                chapterIndex = 0,
                chapterCount = 1,
                progressFraction = 1f,
                isFinished = true,
            ),
        )
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()

        val planned = viewModel.uiState.value.continueSeries
        assertEquals(1, planned.size)
        assertEquals("kv2", planned.single().book.id)
    }

    @Test
    fun aPartnerPersistedMidFetchDoesNotRestartTheLane() = runTest {
        // F8.5 review round (major 2): the resolver persists the partner
        // DURING the lane's first fetch - setPartner re-emits follows - and
        // the same-identity refresh must NOT cancel/restart the running
        // fetch. The listings are fetched exactly once per follow.
        seedSeriesLane()
        // The partner's source is disabled: the resolver's gate returns
        // before any probe, so this JVM test never touches the network.
        settingsRepository.state.value = AppSettings(enabledSources = listOf("KNIGAVUHE"))
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        val followNoPartner = kvFollow().copy(partner = null)
        entitySearchRepository.hangSources = setOf(BookSource.KNIGAVUHE)
        followRepository.follows.value = listOf(followNoPartner)
        testScheduler.advanceUntilIdle() // the fetch hangs on KNIGAVUHE
        val kvCallsWhileHanging = entitySearchRepository.booksForCalls
            .count { it.source == BookSource.KNIGAVUHE }
        assertEquals(1, kvCallsWhileHanging)

        // The resolver persists mid-fetch (the stub writes the follow, the
        // follows flow re-emits, the collector refreshes).
        followRepository.setPartner(
            FollowEntityType.SERIES,
            BookSource.KNIGAVUHE,
            "kh",
            SeriesPartner(BookSource.AKNINGA, "Химеролог", "Химеролог", 1L),
        )
        testScheduler.advanceUntilIdle()
        val kvCallsAfterEmission = entitySearchRepository.booksForCalls
            .count { it.source == BookSource.KNIGAVUHE }
        assertEquals(
            "the same-identity refresh must not restart the fetch",
            kvCallsWhileHanging,
            kvCallsAfterEmission,
        )

        // The fetch completes ONCE - the Retry (force) supersedes the hung
        // job and lands the row from the same single-own-fetch pattern.
        entitySearchRepository.hangSources = emptySet()
        viewModel.onRetrySeriesLane()
        testScheduler.advanceUntilIdle()
        assertEquals(
            "one hung attempt + one retry: no silent restarts in between",
            2,
            entitySearchRepository.booksForCalls.count { it.source == BookSource.KNIGAVUHE },
        )
        assertEquals("kv1", viewModel.uiState.value.continueSeries.single().book.id)
    }

    @Test
    fun aDisabledPartnerSourceLosesItsRowsAtPlanTime() = runTest {
        // F8.5 review round (minor 4): disabling the partner's source after
        // the fetch removes its rows from the planned lane.
        entitySearchRepository.supported = setOf(BookSource.KNIGAVUHE, BookSource.AKNINGA)
        entitySearchRepository.seriesBooks = mapOf(
            BookSource.KNIGAVUHE to listOf(
                Book("kv1", BookSource.KNIGAVUHE, "Книга 1", "Сапфир", seriesPosition = "1.", workKey = "one"),
                Book("kv2", BookSource.KNIGAVUHE, "Книга 2", "Сапфир", seriesPosition = "2."),
            ),
            BookSource.AKNINGA to listOf(
                Book("alternate", BookSource.AKNINGA, "Книга 1", "Сапфир", seriesPosition = "1.", workKey = "one"),
                Book("ak1", BookSource.AKNINGA, "Ак книга", "Сапфир", seriesPosition = "3."),
            ),
        )
        playbackRepository.continueItemsState.value = listOf(
            org.readaloud.app.domain.model.ContinueItem(
                book = Book("kv1", BookSource.KNIGAVUHE, "Книга 1", "Сапфир"),
                position = PlaybackPosition("kv1", BookSource.KNIGAVUHE, "ch1", 60_000, 1L),
                chapterIndex = 0,
                chapterCount = 1,
                progressFraction = 1f,
                isFinished = true,
            ),
            org.readaloud.app.domain.model.ContinueItem(
                book = Book("kv2", BookSource.KNIGAVUHE, "Книга 2", "Сапфир"),
                position = PlaybackPosition("kv2", BookSource.KNIGAVUHE, "ch2", 60_000, 2L),
                chapterIndex = 0,
                chapterCount = 1,
                progressFraction = 1f,
                isFinished = true,
            ),
        )
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()
        // Both own volumes finished; the partner's labelled 3. is the
        // evidenced next instalment.
        assertEquals("ak1", viewModel.uiState.value.continueSeries.single().book.id)

        // The partner source is disabled: its row disappears and, with the
        // own section exhausted, the lane offers nothing for the series.
        settingsRepository.state.value = AppSettings(enabledSources = listOf("KNIGAVUHE"))
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.continueSeries.isEmpty())
    }

    @Test
    fun aFailedListingIsNotCachedAndIsRefetched() = runTest {
        // F8.5 review round (minor 8): a listing set with failures is never
        // cached - the failing follow is refetched on the next rebuild and
        // lands after a Retry.
        seedSeriesLane()
        entitySearchRepository.throwSources = setOf(BookSource.KNIGAVUHE)
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()
        assertEquals(1, entitySearchRepository.booksForCalls.size)
        assertTrue(viewModel.uiState.value.continueSeriesError)

        // A same-identity rebuild refetches: nothing was cached. (The flows
        // go through an empty emission first - StateFlow dedupes equal
        // lists - mirroring a follow set that settles to the same series.)
        followRepository.follows.value = emptyList()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()
        assertEquals(2, entitySearchRepository.booksForCalls.size)

        // The failure clears; the Retry lands the row - refetching the OWN
        // listing and, with the partner's source enabled, the partner's too.
        entitySearchRepository.throwSources = emptySet()
        viewModel.onRetrySeriesLane()
        testScheduler.advanceUntilIdle()
        assertEquals(
            3,
            entitySearchRepository.booksForCalls.count { it.source == BookSource.KNIGAVUHE },
        )
        assertEquals(1, entitySearchRepository.booksForCalls.count { it.source == BookSource.AKNINGA })
        assertEquals("kv1", viewModel.uiState.value.continueSeries.single().book.id)
    }

    @Test
    fun aLapsedCacheRefetchesOnTheCollectorPath() = runTest {
        // F8.5 review round (minor 5): the collector honors the TTL - a
        // lapsed cache refetches instead of planning from stale listings.
        seedSeriesLane()
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()
        assertEquals(2, entitySearchRepository.booksForCalls.size)

        // A position save lands after the TTL: the collector refetches.
        viewModel.nowMs = { System.currentTimeMillis() + 11 * 60_000 }
        playbackRepository.positionsState.value = listOf(
            PlaybackPosition("kv1", BookSource.KNIGAVUHE, "ch1", 1_000, 2L),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(4, entitySearchRepository.booksForCalls.size)
    }

    @Test
    fun aDisabledPartnerSourceIsNeverFetched() = runTest {
        // F8.5 review round (nit): the fetch-time enablement gate - with the
        // partner's source disabled, its listing is never requested.
        entitySearchRepository.supported = setOf(BookSource.KNIGAVUHE, BookSource.AKNINGA)
        entitySearchRepository.seriesBooks = mapOf(
            BookSource.KNIGAVUHE to listOf(
                Book("kv1", BookSource.KNIGAVUHE, "Книга 1", "Сапфир", seriesPosition = "1."),
            ),
            BookSource.AKNINGA to listOf(
                Book("ak1", BookSource.AKNINGA, "Ак книга", "Сапфир"),
            ),
        )
        settingsRepository.state.value = AppSettings(enabledSources = listOf("KNIGAVUHE"))
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()

        assertTrue(entitySearchRepository.booksForCalls.none { it.source == BookSource.AKNINGA })
        assertEquals("kv1", viewModel.uiState.value.continueSeries.single().book.id)
    }

    @Test
    fun followFlowAThenBThenAPlansFromFreshCacheAWithoutStickingOnLoading() = runTest {
        // F8.5 review round (new MAJOR): follows A -> B -> A. The A cache is
        // still fresh when the flow returns to A, so the refresh plans from
        // it and CANCELS the in-flight B fetch - the lane must not stick on
        // loading with neither identity planned.
        seedSeriesLane()
        entitySearchRepository.seriesBooks = entitySearchRepository.seriesBooks + (
            BookSource.ABS_SERVER to listOf(
                Book("abs1", BookSource.ABS_SERVER, "Abs Book", "Author", seriesPosition = "1."),
            )
        )
        entitySearchRepository.supported = entitySearchRepository.supported + BookSource.ABS_SERVER
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        // A: the KNIGAVUHE follow loads (own + persisted partner).
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()
        assertEquals(2, entitySearchRepository.booksForCalls.size)
        assertEquals("kv1", viewModel.uiState.value.continueSeries.single().book.id)

        // B: the flow moves to an ABS series whose fetch hangs in flight.
        entitySearchRepository.hangSources = setOf(BookSource.ABS_SERVER)
        followRepository.follows.value = listOf(
            Follow(
                id = "SERIES:ABS_SERVER:abs1",
                type = FollowEntityType.SERIES,
                source = BookSource.ABS_SERVER,
                externalId = "abs1",
                displayName = "Abs Cycle",
                followedAt = 1L,
            ),
        )
        testScheduler.advanceUntilIdle()
        val absCallsWhileHanging = entitySearchRepository.booksForCalls
            .count { it.source == BookSource.ABS_SERVER }
        assertEquals(1, absCallsWhileHanging)

        // Back to A BEFORE B's fetch lands: A's cache is fresh - the replan
        // cancels B and clears the loading state with A's row.
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()
        assertFalse(viewModel.uiState.value.continueSeriesLoading)
        assertEquals("kv1", viewModel.uiState.value.continueSeries.single().book.id)

        // B's in-flight fetch was superseded, not completed or re-run.
        assertEquals(
            absCallsWhileHanging,
            entitySearchRepository.booksForCalls.count { it.source == BookSource.ABS_SERVER },
        )
    }

    @Test
    fun aFailingFollowHidesOnlyItsOwnRowAndIsRefetched() = runTest {
        // F8.5 review round (minor 1): one failing follow must not hide the
        // successful candidates - the served follow still plans, the failed
        // lane keeps the error/Retry affordance, and nothing (not even the
        // partial set) is cached, so the failed follow is refetched.
        seedSeriesLane()
        entitySearchRepository.throwSources = setOf(BookSource.AKNINGA)
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow(), kvAknigaFollow())
        testScheduler.advanceUntilIdle()

        // The successful KNIGAVUHE follow plans (minor 1: one failing follow
        // must not hide the served rows); the failed AKNINGA listing is not
        // cached, so it is refetched on the next rebuild. The shelf state is
        // SUCCESS while rows exist - the failed follow's refetch is the
        // Retry affordance (per-follow error surfaces stay out of scope).
        assertEquals("kv1", viewModel.uiState.value.continueSeries.single().book.id)
        assertFalse(viewModel.uiState.value.continueSeriesError)
        // Three calls: the KV own listing, the KV follow's partner page and
        // the AKNINGA follow's own page (all AKNINGA-sourced calls throw).
        val kvCalls = entitySearchRepository.booksForCalls.count { it.source == BookSource.KNIGAVUHE }
        val akCalls = entitySearchRepository.booksForCalls.count { it.source == BookSource.AKNINGA }
        assertEquals(1, kvCalls)
        assertEquals(2, akCalls)

        // A plan-input change with NO cache plans nothing extra (no refetch
        // loop), and a re-emission refetches BOTH follows.
        playbackRepository.positionsState.value = listOf(
            PlaybackPosition("kv1", BookSource.KNIGAVUHE, "ch1", 1_000, 1L),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(3, entitySearchRepository.booksForCalls.size)

        followRepository.follows.value = emptyList()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow(), kvAknigaFollow())
        testScheduler.advanceUntilIdle()
        assertEquals(
            "the failed follow is refetched (nothing was cached)",
            6,
            entitySearchRepository.booksForCalls.size,
        )
        assertEquals(2, entitySearchRepository.booksForCalls.count { it.source == BookSource.KNIGAVUHE })
    }

    private fun kvAknigaFollow() = Follow(
        id = "SERIES:AKNINGA:himerolog",
        type = FollowEntityType.SERIES,
        source = BookSource.AKNINGA,
        externalId = "himerolog",
        displayName = "Химеролог",
        followedAt = 1L,
    )

    @Test
    fun theTtlPathNeverCancelsARunningSameIdentityFetch() = runTest {
        // F8.5 review round (minor 2): with a lapsed cache, the collector's
        // TTL refresh starts the refetch - and a SECOND TTL firing while that
        // same-identity fetch is still running must return instead of
        // cancelling it.
        seedSeriesLane()
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        followRepository.follows.value = listOf(kvFollow())
        testScheduler.advanceUntilIdle()
        assertEquals(2, entitySearchRepository.booksForCalls.size) // own + partner

        viewModel.nowMs = { System.currentTimeMillis() + 11 * 60_000 }
        entitySearchRepository.hangSources = setOf(BookSource.KNIGAVUHE)
        playbackRepository.positionsState.value = listOf(
            PlaybackPosition("kv1", BookSource.KNIGAVUHE, "ch1", 1_000, 1L),
        )
        testScheduler.advanceUntilIdle() // the lapsed-TTL refetch hangs on KNIGAVUHE
        val kvCallsWhileHanging = entitySearchRepository.booksForCalls
            .count { it.source == BookSource.KNIGAVUHE }

        // Another plan-input change fires the TTL path again: the running
        // same-identity fetch must not be cancelled or duplicated.
        playbackRepository.positionsState.value = listOf(
            PlaybackPosition("kv1", BookSource.KNIGAVUHE, "ch1", 2_000, 2L),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(
            kvCallsWhileHanging,
            entitySearchRepository.booksForCalls.count { it.source == BookSource.KNIGAVUHE },
        )

        // The Retry supersedes the hung fetch and lands the row (the probe
        // positions are cleared first: an unfinished current book would
        // suppress its series, which is the planner's own rule).
        entitySearchRepository.hangSources = emptySet()
        playbackRepository.positionsState.value = emptyList()
        viewModel.onRetrySeriesLane()
        testScheduler.advanceUntilIdle()
        assertEquals(
            3,
            entitySearchRepository.booksForCalls.count { it.source == BookSource.KNIGAVUHE },
        )
        assertEquals("kv1", viewModel.uiState.value.continueSeries.single().book.id)
    }

    // --- Popular chart rows (English popularity, external opt-in toggle) ---

    private fun chartEntry(id: String, feedPosition: Int) =
        org.readaloud.app.domain.model.PopularRanking.Ranked.ChartRanked(
            listing = org.readaloud.app.domain.model.ExternalListing(
                provider = org.readaloud.app.domain.model.ExternalProviderId.AUDIBLE,
                storefront = "US",
                listingId = id,
                title = "Chart $id",
                author = "Author",
                narrator = null,
                coverUrl = null,
                detailUrl = "https://www.audible.com/pd/$id",
                price = null,
                currency = null,
                rating = null,
                language = "en",
            ),
            measure = org.readaloud.app.domain.model.PopularRanking.Measure.AUDIBLE_BESTSELLERS,
            feedPosition = feedPosition,
        )

    private fun popularShelf(viewModel: HomeViewModel) =
        viewModel.uiState.value.shelves.firstOrNull {
            it.type == org.readaloud.app.domain.model.ShelfType.POPULAR
        }

    @Test
    fun nativeRankDoesNotCompeteWithLocalListenerCounts() = runTest {
        chartsLoader.entries = listOf(chartEntry("best1", 0), chartEntry("best2", 1))
        playbackRepository.continueItemsState.value = listOf(
            org.readaloud.app.domain.model.ContinueItem(
                book = Book("local", BookSource.LIBRIVOX, "Book local", "A", listenersCount = 500),
                position = PlaybackPosition("local", BookSource.LIBRIVOX, "ch1", 60_000, 1L),
                chapterIndex = 0, chapterCount = 1, progressFraction = 0.3f, isFinished = false,
            ),
        )
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        settingsRepository.state.value = AppSettings(includeExternalInRecommendations = true)
        testScheduler.advanceUntilIdle()
        assertTrue(chartsLoader.requestedStorefronts.isNotEmpty())
        val shelf = popularShelf(viewModel)
        val items = shelf?.items ?: emptyList()
        assertEquals(
            "Book local",
            items.first().book?.title,
        )
        assertEquals(1, items.size)
        val chart = viewModel.uiState.value.profileItems.getValue("default-bestsellers")
        assertEquals(listOf("best1", "best2"), chart.map { it.externalListing?.listingId })
        assertEquals(listOf(1, 2), chart.map { it.providerRank })
    }

    @Test
    fun unpinnedFeedsNeverAddShelvesEvenWhenChartsAreLoaded() = runTest {
        chartsLoader.entries = listOf(chartEntry("best1", 0))
        val viewModel = createViewModel()
        for (mixed in listOf(false, true, false)) {
            settingsRepository.state.value = AppSettings(includeExternalInRecommendations = mixed)
            testScheduler.advanceUntilIdle()
            assertTrue(chartsLoader.requestedStorefronts.isNotEmpty())
            val state = viewModel.uiState.value
            assertEquals(mixed, state.profileItems.getValue("default-bestsellers").isNotEmpty())
            assertTrue(state.shelves.none { it.type == ShelfType.RECENTLY_AVAILABLE || it.profile != null })
            assertTrue(state.shelves.flatMap { it.items }.none { it.externalListing != null })
        }
    }

    @Test
    fun aChartOutageKeepsTheLocalPopularLane() = runTest {
        chartsLoader.failNext = true
        playbackRepository.continueItemsState.value = listOf(
            org.readaloud.app.domain.model.ContinueItem(
                book = Book("local", BookSource.LIBRIVOX, "Book local", "A", listenersCount = 500),
                position = PlaybackPosition("local", BookSource.LIBRIVOX, "ch1", 60_000, 1L),
                chapterIndex = 0, chapterCount = 1, progressFraction = 0.3f, isFinished = false,
            ),
        )
        val viewModel = createViewModel()
        settingsRepository.state.value = AppSettings(includeExternalInRecommendations = true)
        testScheduler.advanceUntilIdle()

        // The failed chart fetch degrades to the lane's local content —
        // never a crash, never an empty lane.
        val shelf = popularShelf(viewModel)
        val items = shelf?.items ?: emptyList()
        assertTrue(items.isNotEmpty())
        assertTrue(items.all { it.externalListing == null })
    }

    // --- Litres popularity-sorted free feed (explicit provenance, separate from New releases) ---

    private fun litresBook(id: String, title: String) =
        Book(id = id, source = BookSource.LITRES, title = title, author = "Author")

    private fun litresPopularShelves(viewModel: HomeViewModel) =
        viewModel.uiState.value.shelves.filter {
            it.type == ShelfType.POPULAR &&
                it.chartMeasure == org.readaloud.app.domain.model.PopularRanking.Measure.FEED_POPULARITY
        }

    @Test
    fun litresPopularFeedRendersInFeedOrderWithoutTouchingNewReleases() = runTest {
        bookRepository.popularFreeFeedBooks = mapOf(
            BookSource.LITRES to listOf(
                litresBook("z", "Zebra title"),
                litresBook("a", "Alpha title"),
                litresBook("m", "Middle title"),
            ),
        )
        val release = Book(id = "nr1", source = BookSource.LIBRIVOX, title = "Fresh release", author = "A")
        discoveryRepository.results = DiscoveryResults(books = listOf(release))
        settingsRepository.state.value = AppSettings(enabledSources = listOf("LITRES"))

        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        assertEquals(listOf(BookSource.LITRES to 0), bookRepository.popularFreeFeedCalls)
        val state = viewModel.uiState.value
        assertEquals(listOf("z", "a", "m"), state.popularFreeFeeds[BookSource.LITRES]?.map { it.id })
        assertEquals(listOf("nr1"), state.newReleases.map { it.id })
        assertFalse(state.newReleasesError)

        val shelves = litresPopularShelves(viewModel)
        assertEquals(1, shelves.size)
        assertEquals(1, state.shelves.count { it.type == ShelfType.POPULAR })
        val shelf = shelves.single()
        assertEquals(listOf("z", "a", "m"), shelf.items.map { it.book?.id })
        assertEquals("POPULAR:LITRES:FEED_POPULARITY", shelf.key)
        assertTrue(shelf.items.all { it.reasonLabelRes == org.readaloud.app.R.string.popular_measure_litres })
    }

    @Test
    fun disabledLitresMakesNoPopularFreeFeedCallAndClearsFeedWhenDisabledLater() = runTest {
        bookRepository.popularFreeFeedBooks = mapOf(
            BookSource.LITRES to listOf(litresBook("z", "Zebra"), litresBook("a", "Alpha")),
        )
        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        assertTrue("LITRES is opt-in and off by default", bookRepository.popularFreeFeedCalls.isEmpty())
        assertTrue(litresPopularShelves(viewModel).isEmpty())

        settingsRepository.state.value = AppSettings(enabledSources = listOf("LITRES"))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(BookSource.LITRES to 0), bookRepository.popularFreeFeedCalls)
        assertEquals(1, litresPopularShelves(viewModel).size)

        settingsRepository.state.value = AppSettings(enabledSources = listOf("LIBRIVOX"))
        testScheduler.advanceUntilIdle()
        assertTrue(litresPopularShelves(viewModel).isEmpty())
        assertTrue(viewModel.uiState.value.popularFreeFeeds.isEmpty())
        assertEquals(1, bookRepository.popularFreeFeedCalls.size)
    }

    @Test
    fun litresPopularFeedOutageIsIsolatedFromNewReleases() = runTest {
        bookRepository.throwOnPopularFreeFeed = true
        val release = Book(id = "nr1", source = BookSource.LIBRIVOX, title = "Fresh release", author = "A")
        discoveryRepository.results = DiscoveryResults(books = listOf(release))
        settingsRepository.state.value = AppSettings(enabledSources = listOf("LITRES"))

        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("nr1"), state.newReleases.map { it.id })
        assertFalse(state.newReleasesError)
        assertFalse(state.newReleasesLoading)
        assertTrue(state.popularFreeFeeds.isEmpty())
        assertTrue(litresPopularShelves(viewModel).isEmpty())
    }

    @Test
    fun stalePopularFreeFeedCompletionAfterDisableNeverRepublishes() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        bookRepository.popularFreeFeedGate = gate
        bookRepository.popularFreeFeedBooks = mapOf(
            BookSource.LITRES to listOf(litresBook("z", "Zebra")),
        )
        settingsRepository.state.value = AppSettings(enabledSources = listOf("LITRES"))

        val viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        assertEquals(1, bookRepository.popularFreeFeedCalls.size)

        settingsRepository.state.value = AppSettings(enabledSources = listOf("LIBRIVOX"))
        testScheduler.advanceUntilIdle()
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.popularFreeFeeds.isEmpty())
        assertTrue(litresPopularShelves(viewModel).isEmpty())
        assertEquals(1, bookRepository.popularFreeFeedCalls.size)
    }
}
