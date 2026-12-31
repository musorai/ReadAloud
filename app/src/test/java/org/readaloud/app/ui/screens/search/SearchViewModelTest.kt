// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.update
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.DiscoveryFocus
import org.readaloud.app.domain.model.DiscoveryMode
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.DownloadDestination
import org.readaloud.app.domain.model.DurationFacet
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.ListeningFacet
import org.readaloud.app.domain.model.MetadataAvailability
import org.readaloud.app.domain.model.MetadataWork
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.SavedSearch
import org.readaloud.app.domain.model.SavedSearchQuery
import org.readaloud.app.domain.model.ExpandedDiscoveryResults
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.ExpandedDiscoveryRepository
import org.readaloud.app.domain.repository.SavedSearchRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * JVM ViewModel tests for the F7.3-F7.10 search logic (the F7.11 rows this
 * package owns): a cancelled search never writes Error, expanded consent
 * resets on user text, an expanded saved search reruns expanded (B10), the
 * focus resets on blank queries and genre mode, the saved-search round trip,
 * the load-more viewport guard and the openWith reset entry.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    // --- Fakes ---

    private class FakeBookRepository : BookRepository {
        val bookmarksFlow = MutableStateFlow<List<Book>>(emptyList())
        val bookmarks = mutableSetOf<String>()

        override suspend fun search(query: org.readaloud.app.domain.model.SearchQuery): org.readaloud.app.domain.model.SourcePage =
            org.readaloud.app.domain.model.SourcePage(books = emptyList())

        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails =
            error("unused in this test")

        override suspend fun getNewReleases(
            source: BookSource,
            page: Int,
            languageOverride: List<String>?,
        ): org.readaloud.app.domain.model.SourcePage =
            org.readaloud.app.domain.model.SourcePage(books = emptyList())

        override fun getBookmarks(): Flow<List<Book>> = bookmarksFlow

        override suspend fun setBookmarked(book: Book, isBookmarked: Boolean) {
            val key = "${book.source.name}:${book.id}"
            if (isBookmarked) bookmarks.add(key) else bookmarks.remove(key)
            bookmarksFlow.update { current ->
                if (isBookmarked) current + book else current.filterNot { it.id == book.id }
            }
        }

        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? = null

        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? =
            null
    }

    private class FakeSettingsRepository : SettingsRepository {
        val state = MutableStateFlow(
            org.readaloud.app.domain.model.AppSettings(
                enabledSources = listOf("LIBRIVOX"),
                expansionDisclosureAccepted = true,
            ),
        )
        override val settings: Flow<org.readaloud.app.domain.model.AppSettings> = state
        override suspend fun setEnabledSources(sources: List<String>) {
            state.update { it.copy(enabledSources = sources) }
        }
        override suspend fun setBrowseSort(sort: BrowseSort) {
            state.update { it.copy(browseSort = sort) }
        }
        override suspend fun setPlaybackSpeed(speed: Float) = error("unused")
        override suspend fun setSkipIntervalSeconds(seconds: Int) = error("unused")
        override suspend fun setCacheLimitBytes(bytes: Long) = error("unused")
        override suspend fun setAutoCleanup(enabled: Boolean) = error("unused")
        override suspend fun setAbsLibraryId(id: String) = error("unused")
        override suspend fun setAbsFolderId(id: String) = error("unused")
        override suspend fun setAbsWifiOnly(enabled: Boolean) = error("unused")
        override suspend fun setDownloadDestination(destination: DownloadDestination) = error("unused")
        override suspend fun setRememberDownloadDestination(remember: Boolean) = error("unused")
        override suspend fun setPreferredLanguages(languages: List<String>) {
            state.update { it.copy(preferredLanguages = languages) }
        }
        override suspend fun setNarrationPreference(preference: org.readaloud.app.domain.model.NarrationPreference) =
            error("unused")
        override suspend fun setDiscoveryInterestGenreIds(ids: List<String>) = error("unused")
        override suspend fun saveDiscoveryInterests(
            ids: List<String>,
            favourites: List<org.readaloud.app.domain.model.DiscoveryFavourite>,
        ) = Unit
        override suspend fun setDiscoveryInterestSetupDone(done: Boolean) = error("unused")
        override suspend fun setIncludeExternalInRecommendations(enabled: Boolean) = error("unused")
        override suspend fun setSearchProvider(provider: org.readaloud.app.domain.model.ExternalProviderId, enabled: Boolean) = error("unused")
        override suspend fun setSearchExternalServices(enabled: Boolean) = error("unused")
        override suspend fun setExternalSearchDisclosureSeen(seen: Boolean) = error("unused")
        override suspend fun setDiscoveryStorefront(storefront: String) = error("unused")
        override suspend fun setSkippedSeriesIds(ids: List<String>) = error("unused")
        override suspend fun addDismissedRecommendation(key: String) = error("unused")
        override suspend fun removeDismissedRecommendation(key: String) = error("unused")
        override suspend fun restoreShelfDefaults() = error("unused")
        override suspend fun setEnrichmentEnabled(enabled: Boolean) = error("unused")
        override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) {
            state.update { it.copy(expansionDisclosureAccepted = accepted) }
        }
        override suspend fun setShelfHidden(typeName: String, visible: Boolean) = error("unused")
        override suspend fun setSourceEnabled(sourceName: String, enabled: Boolean) = error("unused")
        override suspend fun addSkippedSeriesId(id: String) = error("unused")
        override suspend fun removeSkippedSeriesId(id: String) = error("unused")
        override suspend fun addPreferredLanguage(tag: String) = error("unused")
        override suspend fun removePreferredLanguage(tag: String) = error("unused")
        override suspend fun clearPreferredLanguages() = error("unused")
        override suspend fun clearHiddenShelves() = error("unused")
        override suspend fun moveSourcePriority(category: ListeningCategory, source: BookSource?, by: Int) = error("unused")

        override suspend fun moveShelf(typeName: String, up: Boolean) = error("unused")
        override suspend fun setUpdateTypeMuted(typeName: String, muted: Boolean) = error("unused")
        override suspend fun setAbsLibrarySelection(libraryId: String, folderId: String) = error("unused")
        override suspend fun clearAbsConnection() = error("unused")
        override suspend fun setShelfOrder(types: List<String>) = error("unused")
        override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) = error("unused")
        override suspend fun setMutedUpdateTypes(types: List<String>) = error("unused")
        override suspend fun setUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest) = error("unused")
        override suspend fun lastDigestAt(): Long? = error("unused")
        override suspend fun setLastDigestAt(epochMs: Long) = error("unused")
    }

    private class FakeSavedSearchRepository : SavedSearchRepository {
        val saved = MutableStateFlow<List<SavedSearch>>(emptyList())
        private var counter = 0
        override fun observeSavedSearches(): Flow<List<SavedSearch>> = saved
        override fun observePinned(): Flow<List<SavedSearch>> = saved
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
        override suspend fun update(saved: SavedSearch) = error("unused")
        override suspend fun delete(id: String) = error("unused")
        override suspend fun setPinned(id: String, pinned: Boolean) = error("unused")
    }

    private class FakeEntitySearchRepository : EntitySearchRepository {
        override fun supports(source: BookSource): Boolean = false
        override suspend fun search(
            query: String,
            source: BookSource,
        ): org.readaloud.app.domain.model.EntitySearchResults =
            org.readaloud.app.domain.model.EntitySearchResults()

        override suspend fun booksFor(
            target: org.readaloud.app.domain.model.EntityRefTarget,
        ): org.readaloud.app.domain.model.EntityBooksPage =
            org.readaloud.app.domain.model.EntityBooksPage()

        override suspend fun genreSuggestions(source: BookSource): List<String> = emptyList()
    }

    private class FakeDiscoveryRepository : DiscoveryRepository {
        val searchCalls = mutableListOf<DiscoveryQuery>()

        /** The next search suspends forever - drives the cancellation test. */
        var hangNextSearch = false

        /**
         * A held search resumes only when the gate completes (F7 re-check):
         * the stale-result test needs the old call to FINISH after its job
         * was replaced, which `awaitCancellation` can never do.
         */
        private var heldSearchGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

        fun releaseHeldSearch() {
            heldSearchGate?.complete(Unit)
        }

        /** Pages for text queries and browse feeds, served in order. */
        val textPages = ArrayDeque<DiscoveryResults>()
        val browsePages = ArrayDeque<DiscoveryResults>()

        override suspend fun search(query: DiscoveryQuery): DiscoveryResults {
            searchCalls.add(query)
            if (hangNextSearch) {
                hangNextSearch = false
                val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
                heldSearchGate = gate
                gate.await()
            }
            return if (query.text.isNotBlank()) {
                textPages.removeFirstOrNull()
            } else {
                browsePages.removeFirstOrNull()
            } ?: DiscoveryResults()
        }

        override suspend fun enabledSources(): List<BookSource> = listOf(BookSource.LIBRIVOX)

        /**
         * B4: scripted per-source streaming. When [streamScript] is queued,
         * searchStream emits EXACTLY those snapshots (with their
         * pendingSources) and never touches search(); otherwise the single-
         * source scope emits search()'s result as one final emission.
         */
        val streamScript = ArrayDeque<DiscoveryResults>()
        private var midStreamGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

        /** Parks the stream after the NEXT emission until opened. */
        fun holdAfterNextEmission() {
            midStreamGate = kotlinx.coroutines.CompletableDeferred()
        }

        fun releaseStream() {
            midStreamGate?.complete(Unit)
            midStreamGate = null
        }

        override fun searchStream(query: DiscoveryQuery): Flow<DiscoveryResults> =
            kotlinx.coroutines.flow.flow {
                if (streamScript.isNotEmpty()) {
                    while (streamScript.isNotEmpty()) {
                        val emission = streamScript.removeFirst()
                        // B1: the LAST scripted emission is the complete one
                        // (mirrors the real repository's exactly-one-complete
                        // emission contract).
                        val out = if (streamScript.isEmpty()) emission.copy(complete = true) else emission
                        emit(out)
                        midStreamGate?.let { it.await() }
                    }
                    return@flow
                }
                val result = search(query) // consumes the queue + hang/gate hooks
                emit(result.copy(complete = true))
            }
    }

    private class FakeExpandedDiscoveryRepository : ExpandedDiscoveryRepository {
        val calls = mutableListOf<DiscoveryQuery>()
        var works: List<MetadataWork> = emptyList()

        /** The next expand suspends forever - drives the cancellation test. */
        var hangNext = false

        /**
         * When set, expand() parks on this gate before returning; opening it
         * lets the run finish (F7 re-check: the expansion-race test needs a
         * tap-time run still in flight when the page-0 refresh fires).
         */
        var gate: MutableStateFlow<Boolean>? = null

        /** Expand calls that ended in cancellation instead of a result. */
        val cancelledCalls = mutableListOf<DiscoveryQuery>()

        override suspend fun expand(
            query: DiscoveryQuery,
            available: DiscoveryResults,
            confirmedPrivateScope: Boolean,
        ): ExpandedDiscoveryResults {
            calls.add(query)
            gate?.let { g ->
                try {
                    g.first { it }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    cancelledCalls.add(query)
                    throw e
                }
            }
            if (hangNext) {
                hangNext = false
                awaitCancellation()
            }
            return ExpandedDiscoveryResults(works = works, failed = false, scopeBlocked = false)
        }
    }

    /**
     * Review round 5, MAJOR 1: a settings flow that SUSPENDS until the gate
     * releases - baseQuery's settings.first() then hangs inside the launched
     * page-0 job, exactly like a slow DataStore read in production.
     */
    /**
     * Review round 5, MAJOR 1 / review round 6, item 6: a settings flow
     * whose NEW collections suspend while the gate is closed - so a page-0
     * job launched by a facet change really hangs inside its settings read
     * (like a slow DataStore read in production) until the test re-opens
     * the gate. Already-subscribed collects are unaffected.
     */
    private class GatedSettingsRepository(
        private val delegate: FakeSettingsRepository,
    ) : SettingsRepository by delegate {
        private val gate = MutableStateFlow(false)
        fun open() {
            gate.value = true
        }

        fun close() {
            gate.value = false
        }

        override val settings: Flow<org.readaloud.app.domain.model.AppSettings> =
            kotlinx.coroutines.flow.flow {
                gate.first { it }
                emitAll(delegate.settings)
            }
    }

    private val bookRepository = FakeBookRepository()
    private val settingsRepository = FakeSettingsRepository()
    private val savedSearchRepository = FakeSavedSearchRepository()
    private val entitySearchRepository = FakeEntitySearchRepository()
    private val discoveryRepository = FakeDiscoveryRepository()
    private val expandedDiscoveryRepository = FakeExpandedDiscoveryRepository()

    private lateinit var viewModel: SearchViewModel

    private fun book(
        id: String,
        source: BookSource = BookSource.LIBRIVOX,
    ) = Book(
        id = id,
        source = source,
        title = "Book $id",
        author = "Author",
    )

    private fun work(key: String) = MetadataWork(
        workKey = key,
        title = "Work $key",
        author = "Author",
        firstPublishYear = null,
        provider = MetadataWork.PROVIDER_OPEN_LIBRARY,
        availability = MetadataAvailability.NONE_IN_SOURCES,
    )

    /** Pages the single viewport event may auto-continue through (B11 cap = 3). */
    private val MAX_AUTO_CONTINUED_PAGES = 3

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        externalSearchOrchestrator: org.readaloud.app.data.repository.ExternalSearchOrchestrator =
            dormantExternalOrchestrator(),
    ): SearchViewModel = SearchViewModel(
        bookRepository = bookRepository,
        settingsRepository = settingsRepository,
        savedSearchRepository = savedSearchRepository,
        entitySearchRepository = entitySearchRepository,
        discoveryRepository = discoveryRepository,
        expandedDiscoveryRepository = expandedDiscoveryRepository,
        externalSearchOrchestrator = externalSearchOrchestrator,
    )

    /** The orchestrator with NO external providers: VM tests exercise the
     *  connected search surface; external behavior has its own tests. */
    private fun dormantExternalOrchestrator(): org.readaloud.app.data.repository.ExternalSearchOrchestrator =
        org.readaloud.app.data.repository.ExternalSearchOrchestrator(
            providers = emptySet(),
            observations = org.readaloud.app.data.repository.RoomProviderObservationRepository(
                FakeObservationDao(),
                org.readaloud.app.util.DiscoveryClock { 0L },
            ),
            json = kotlinx.serialization.json.Json,
        )

    private class RecordingExternalProvider : org.readaloud.app.domain.repository.ExternalCatalogRepository {
        override val provider = org.readaloud.app.domain.model.ExternalProviderId.AUDIBLE
        val searchCalls = mutableListOf<String>()

        override fun supports(storefront: String): Boolean = true

        override suspend fun search(
            query: String,
            storefront: String,
            page: Int,
        ): org.readaloud.app.domain.model.ExternalSearchPage {
            searchCalls += query
            return org.readaloud.app.domain.model.ExternalSearchPage(listings = emptyList(), hasMore = false)
        }
    }

    /** Minimal in-memory observation DAO for the dormant orchestrator. */
    private class FakeObservationDao :
        org.readaloud.app.data.local.db.dao.ProviderObservationDao {
        private val rows = mutableMapOf<String, org.readaloud.app.data.local.db.entity.ProviderObservationEntity>()
        private fun key(e: org.readaloud.app.data.local.db.entity.ProviderObservationEntity) =
            "${e.providerId}|${e.market}|${e.entityKind}|${e.entityId}"
        override suspend fun upsert(observation: org.readaloud.app.data.local.db.entity.ProviderObservationEntity) {
            rows[key(observation)] = observation
        }
        override suspend fun get(providerId: String, market: String, entityKind: String, entityId: String) =
            rows["${providerId}|${market}|${entityKind}|${entityId}"]
        override suspend fun getFreshPartition(providerId: String, market: String, entityKind: String, nowEpochMs: Long) =
            rows.values.filter { it.providerId == providerId && it.market == market && it.entityKind == entityKind && it.expiresAt > nowEpochMs }
        override suspend fun purgeExpired(nowEpochMs: Long) {
            rows.entries.removeAll { it.value.expiresAt <= nowEpochMs }
        }
        override suspend fun purgeStaleMatcherVersions(matcherVersion: String) {
            rows.entries.removeAll { it.value.entityKind == "AMBIGUOUS" && it.value.matcherVersion != matcherVersion }
        }
    }

    // --- Review round 4: items 1, 3, 5 (F7.2 paging) ---

    @Test
    fun loadMoreCarriesPageZeroContinuationsToTheRepository() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        // Page 0 lands results whose sources name their next pages.
        discoveryRepository.textPages.addLast(
            DiscoveryResults(
                books = listOf(book("b1")),
                hasMore = true,
                continuations = mapOf(BookSource.LIBRIVOX to "5"),
            ),
        )
        viewModel.onQueryChanged("kafka")
        testScheduler.advanceUntilIdle()
        assertEquals(0, discoveryRepository.searchCalls.last().page)
        assertEquals(
            "page 0 runs without cursors",
            emptyMap<BookSource, String>(),
            discoveryRepository.searchCalls.last().cursors,
        )

        viewModel.loadMore()
        testScheduler.advanceUntilIdle()

        // Review round 4, item 1: the query that reached the repository
        // carries page 0's continuations (SearchSession used to wipe them
        // with an emptyMap default - every load-more read page 0).
        val second = discoveryRepository.searchCalls.last()
        assertEquals(1, second.page)
        assertEquals(mapOf(BookSource.LIBRIVOX to "5"), second.cursors)
    }

    @Test
    fun midSessionFailureKeepsTheFailedSourcePreviousCursor() = runTest {
        viewModel = createViewModel()
        // Two sources so the merge rule is observable per source.
        settingsRepository.state.update {
            it.copy(enabledSources = listOf("LIBRIVOX", "INTERNET_ARCHIVE"))
        }
        testScheduler.advanceUntilIdle()
        // Page 0: both sources continue at their page 2.
        discoveryRepository.textPages.addLast(
            DiscoveryResults(
                books = listOf(book("b1")),
                hasMore = true,
                continuations = mapOf(
                    BookSource.LIBRIVOX to "2",
                    BookSource.INTERNET_ARCHIVE to "2",
                ),
            ),
        )
        viewModel.onQueryChanged("both")
        testScheduler.advanceUntilIdle()
        // Page 1: INTERNET_ARCHIVE fails (no continuation), LIBRIVOX continues.
        discoveryRepository.textPages.addLast(
            DiscoveryResults(
                books = listOf(book("b2")),
                hasMore = true,
                continuations = mapOf(BookSource.LIBRIVOX to "3"),
            ),
        )
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        // Review round 4, item 3: the failed source keeps its PREVIOUS
        // cursor (retry its own next page), it never restarts at page 0.
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        val third = discoveryRepository.searchCalls.last()
        assertEquals(2, third.page)
        assertEquals(
            mapOf(BookSource.LIBRIVOX to "3", BookSource.INTERNET_ARCHIVE to "2"),
            third.cursors,
        )
    }

    @Test
    fun loadMoreInsideTheDebounceDoesNotAppendTheNewQuery() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        // The LANDED query with a pagination offer.
        discoveryRepository.textPages.addLast(
            DiscoveryResults(books = listOf(book("l1")), hasMore = true),
        )
        viewModel.onQueryChanged("landed")
        testScheduler.advanceUntilIdle()
        assertEquals("landed", discoveryRepository.searchCalls.last().text)

        // The user types NEW text: the debounce is pending, so there is no
        // landed pagination to continue (review round 4, item 5).
        viewModel.onQueryChanged("typing more")
        assertFalse("the pagination offer is retired during the debounce", viewModel.uiState.value.canLoadMore)
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        // Only the debounce's fresh page-0 run fired - no append anywhere.
        assertEquals("typing more", discoveryRepository.searchCalls.last().text)
        assertEquals(0, discoveryRepository.searchCalls.last().page)
        assertTrue(
            "no page-1 append for the new text",
            discoveryRepository.searchCalls.none { it.page == 1 },
        )
    }

    @Test
    fun aFacetChangeRetiresThePaginationBeforeThePageZeroJobRuns() = runTest {
        val gated = GatedSettingsRepository(settingsRepository)
        viewModel = SearchViewModel(
            bookRepository = bookRepository,
            settingsRepository = gated,
            savedSearchRepository = savedSearchRepository,
            entitySearchRepository = entitySearchRepository,
            discoveryRepository = discoveryRepository,
            expandedDiscoveryRepository = expandedDiscoveryRepository,
            externalSearchOrchestrator = dormantExternalOrchestrator(),
        )
        // The gate opens for the init browse and the "landed" search.
        gated.open()
        discoveryRepository.textPages.addLast(
            DiscoveryResults(books = listOf(book("l1")), hasMore = true),
        )
        viewModel.onQueryChanged("landed")
        testScheduler.advanceUntilIdle()
        assertEquals("landed", discoveryRepository.searchCalls.last().text)
        assertTrue(viewModel.uiState.value.canLoadMore)

        // Review round 6, item 6: re-gate, then the facet change - its
        // page-0 job now SUSPENDS inside its settings read.
        gated.close()
        viewModel.onGenreToggled("Drama")
        assertFalse("retired synchronously", viewModel.uiState.value.canLoadMore)
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        assertTrue(
            "the genre page-0 job is still suspended on settings",
            discoveryRepository.searchCalls.none { it.genres == listOf("Drama") },
        )

        // Re-open: only the new genre page 0 runs - no append of the old
        // query anywhere.
        gated.open()
        testScheduler.advanceUntilIdle()
        val genreCall = discoveryRepository.searchCalls.last()
        assertEquals(listOf("Drama"), genreCall.genres)
        assertEquals(0, genreCall.page)
        assertTrue(
            "no page-1 append of the old query",
            discoveryRepository.searchCalls.none { it.page == 1 },
        )
    }

    @Test
    fun genreLoadMoreContinuesTheLandedLanguagesAndFocus() = runTest {
        // Review round 6, item 1: the genre append continues the LANDED query
        // exactly - a settings language change after page 0 must not leak
        // into page N+1.
        viewModel = createViewModel()
        settingsRepository.state.update {
            it.copy(preferredLanguages = listOf("en"))
        }
        // Let the initial feed settle before selecting the genre.
        discoveryRepository.browsePages.addLast(DiscoveryResults())
        testScheduler.advanceUntilIdle()
        discoveryRepository.browsePages.addLast(
            DiscoveryResults(
                books = listOf(book("g1")),
                hasMore = true,
                continuations = mapOf(BookSource.LIBRIVOX to "2"),
            ),
        )
        viewModel.onGenreToggled("Drama")
        testScheduler.advanceUntilIdle()
        val pageZero = discoveryRepository.searchCalls.last()
        assertEquals(listOf("Drama"), pageZero.genres)
        assertEquals(listOf("en"), pageZero.languages)
        assertEquals(DiscoveryFocus.ALL, pageZero.focus)

        // The settings change AFTER page 0 lands.
        settingsRepository.state.update {
            it.copy(preferredLanguages = listOf("de"))
        }
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()

        val appendCall = discoveryRepository.searchCalls.last()
        assertEquals("the append continues the landed page", 1, appendCall.page)
        assertEquals(
            "the landed languages survive",
            listOf("en"),
            appendCall.languages,
        )
        assertEquals(DiscoveryFocus.ALL, appendCall.focus)
        assertEquals(
            "the landed cursors ride along",
            mapOf(BookSource.LIBRIVOX to "2"),
            appendCall.cursors,
        )
    }

    @Test
    fun anAppendWhereEverySourceFailsKeepsTheListAndOffersARetry() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        discoveryRepository.textPages.addLast(
            DiscoveryResults(
                books = listOf(book("b1")),
                hasMore = true,
                continuations = mapOf(BookSource.LIBRIVOX to "2"),
            ),
        )
        viewModel.onQueryChanged("kept")
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("b1"), viewModel.uiState.value.books.map { it.id })

        // The append: EVERY source fails (LIBRIVOX only here) -> allFailed.
        discoveryRepository.textPages.addLast(
            DiscoveryResults(
                books = emptyList(),
                outcomes = listOf(
                    org.readaloud.app.domain.model.SourceOutcome(
                        BookSource.LIBRIVOX,
                        org.readaloud.app.domain.model.SourceStatus.FAILED,
                        "boom",
                    ),
                ),
            ),
        )
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()

        // Review round 5, MAJOR 2: the list stays, the footer names the
        // failure, pagination stays usable through the retry.
        assertEquals("the list is kept", listOf("b1"), viewModel.uiState.value.books.map { it.id })
        assertEquals(SearchStatus.Success, viewModel.uiState.value.status)
        assertEquals(SearchErrorKind.GENERIC, viewModel.uiState.value.appendError)
        assertTrue(viewModel.uiState.value.canLoadMore)

        // The retry continues with the KEPT cursors (the failed page
        // contributed none, so the map is still {LIBRIVOX: "2"}).
        discoveryRepository.textPages.addLast(
            DiscoveryResults(
                books = listOf(book("b2")),
                hasMore = true,
                continuations = mapOf(BookSource.LIBRIVOX to "3"),
            ),
        )
        viewModel.onAppendRetry()
        testScheduler.advanceUntilIdle()
        val retryCall = discoveryRepository.searchCalls.last()
        assertEquals(2, retryCall.page)
        assertEquals(mapOf(BookSource.LIBRIVOX to "2"), retryCall.cursors)
        assertEquals(listOf("b1", "b2"), viewModel.uiState.value.books.map { it.id })
        assertNull(viewModel.uiState.value.appendError)
    }

    @Test
    fun anAllRateLimitedAppendNamesRateLimiting() = runTest {
        // Review round 5, minor 5: the RATE_LIMITED text mapping - the
        // append error carries the dedicated kind (the screen renders
        // search_error_rate_limited for it).
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        discoveryRepository.textPages.addLast(
            DiscoveryResults(books = listOf(book("b1")), hasMore = true),
        )
        viewModel.onQueryChanged("throttled")
        testScheduler.advanceUntilIdle()
        discoveryRepository.textPages.addLast(
            DiscoveryResults(
                books = emptyList(),
                outcomes = listOf(
                    org.readaloud.app.domain.model.SourceOutcome(
                        BookSource.LIBRIVOX,
                        org.readaloud.app.domain.model.SourceStatus.RATE_LIMITED,
                        "rate limited",
                    ),
                ),
            ),
        )
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        assertEquals(SearchErrorKind.RATE_LIMITED, viewModel.uiState.value.appendError)
    }

    @Test
    fun anAllUnsupportedPageZeroStaysGenericNotNetwork() = runTest {
        // Review round 5, minor 1: the failure-kind mapping guards on
        // failureStatuses being non-empty - an all-UNSUPPORTED page 0 is a
        // GENERIC error, never the network message.
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        discoveryRepository.textPages.addLast(
            DiscoveryResults(
                books = emptyList(),
                outcomes = listOf(
                    org.readaloud.app.domain.model.SourceOutcome(
                        BookSource.LIBRIVOX,
                        org.readaloud.app.domain.model.SourceStatus.UNSUPPORTED,
                        "genre-unsupported",
                    ),
                ),
            ),
        )
        viewModel.onQueryChanged("unsupported")
        testScheduler.advanceUntilIdle()
        assertEquals(SearchStatus.Error, viewModel.uiState.value.status)
        assertEquals(SearchErrorKind.GENERIC, viewModel.uiState.value.errorKind)
    }

    @Test
    fun aTimedOutOutcomeCarriesTheTimeoutWording() = runTest {
        // Review: a TIMED_OUT source surfaces the "did not respond in time"
        // wording (sourceOutcomeNoteRes), never the "unavailable" one - and
        // the outcome itself rides the uiState to the screen.
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        discoveryRepository.textPages.addLast(
            DiscoveryResults(
                books = listOf(book("b1")),
                outcomes = listOf(
                    org.readaloud.app.domain.model.SourceOutcome(
                        BookSource.LIBRIVOX,
                        org.readaloud.app.domain.model.SourceStatus.TIMED_OUT,
                        "did not respond in time",
                    ),
                ),
            ),
        )
        viewModel.onQueryChanged("slow source")
        testScheduler.advanceUntilIdle()
        val outcome = viewModel.uiState.value.outcomes.firstOrNull {
            it.status == org.readaloud.app.domain.model.SourceStatus.TIMED_OUT
        }
        assertTrue("the TIMED_OUT outcome reaches the ui state", outcome != null)
        assertEquals(
            "did not respond in time",
            outcome!!.detail,
        )
        assertEquals(
            "the note wording for TIMED_OUT is the timeout string",
            R.string.source_timed_out_note,
            sourceOutcomeNoteRes(org.readaloud.app.domain.model.SourceStatus.TIMED_OUT),
        )
        assertEquals(
            "the wording for everything else is the unavailable string",
            R.string.source_unavailable_note,
            sourceOutcomeNoteRes(org.readaloud.app.domain.model.SourceStatus.FAILED),
        )
    }

    // --- B4 streaming tests ---

    private fun streamSnapshot(
        books: List<Book>,
        pending: List<BookSource>,
        outcomes: List<org.readaloud.app.domain.model.SourceOutcome> = emptyList(),
        allFailed: Boolean = false,
    ): DiscoveryResults {
        val results = DiscoveryResults(
            books = books,
            outcomes = outcomes,
            pendingSources = pending,
        )
        return if (allFailed) {
            results.copy(
                outcomes = outcomes.ifEmpty {
                    listOf(
                        org.readaloud.app.domain.model.SourceOutcome(
                            BookSource.LIBRIVOX, org.readaloud.app.domain.model.SourceStatus.FAILED, "boom",
                        ),
                    )
                },
            )
        } else {
            results
        }
    }

    @Test
    fun aFastSourceStreamsBeforeTheSlowSourceFinishes() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // let the init browse feed settle first
        viewModel.onQueryChanged("stream") // retires + cancels init; debounce queued
        // Snapshot 1: LIBRIVOX done, IA still pending. Snapshot 2: final.
        discoveryRepository.streamScript.addLast(
            streamSnapshot(
                books = listOf(book("fast")),
                pending = listOf(BookSource.INTERNET_ARCHIVE),
            ),
        )
        discoveryRepository.streamScript.addLast(
            streamSnapshot(
                books = listOf(book("fast"), book("slow", source = BookSource.INTERNET_ARCHIVE)),
                pending = emptyList(),
            ),
        )
        discoveryRepository.holdAfterNextEmission()
        viewModel.onQueryChanged("stream")
        testScheduler.advanceUntilIdle()
        // After snapshot 1: the fast books show, the in-progress line names IA.
        assertEquals(listOf("fast"), viewModel.uiState.value.books.map { it.id })
        assertEquals(
            listOf(BookSource.INTERNET_ARCHIVE),
            viewModel.uiState.value.pendingSources,
        )
        assertFalse(viewModel.uiState.value.canLoadMore)
        // Release: the final emission adds the slow source's books.
        discoveryRepository.releaseStream()
        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf("LIBRIVOX:fast", "INTERNET_ARCHIVE:slow"),
            viewModel.uiState.value.books.map { "${it.source.name}:${it.id}" },
        )
        assertTrue(viewModel.uiState.value.pendingSources.isEmpty())
    }

    @Test
    fun canLoadMoreAndCursorsArriveOnlyWithTheFinalEmission() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // let the init browse feed settle first
        viewModel.onQueryChanged("cursors") // retires + cancels init; debounce queued
        // Snapshot 1 carries a continuation (page 0) - it must NOT become the
        // landed cursor state until the stream ends.
        discoveryRepository.streamScript.addLast(
            streamSnapshot(
                books = listOf(book("p0")),
                pending = listOf(BookSource.INTERNET_ARCHIVE),
            ).copy(
                hasMore = true,
                continuations = mapOf(BookSource.LIBRIVOX to "7"),
            ),
        )
        discoveryRepository.streamScript.addLast(
            streamSnapshot(
                books = listOf(book("p0")),
                pending = emptyList(),
            ).copy(
                hasMore = true,
                continuations = mapOf(BookSource.LIBRIVOX to "3"),
            ),
        )
        discoveryRepository.holdAfterNextEmission()
        viewModel.onQueryChanged("cursors")
        testScheduler.advanceUntilIdle()
        assertFalse("canLoadMore stays false mid-stream", viewModel.uiState.value.canLoadMore)
        discoveryRepository.releaseStream()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.canLoadMore)
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        // The load-more query carries the FINAL emission's cursor (3), not the
        // mid-stream one (7).
        assertEquals(
            mapOf(BookSource.LIBRIVOX to "3"),
            discoveryRepository.searchCalls.last().cursors,
        )
    }

    @Test
    fun anAppendStreamsAndDeduplicatesAgainstTheExistingList() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // let the init browse feed settle first
        discoveryRepository.textPages.addLast(
            DiscoveryResults(
                books = listOf(
                    book("keep1"),
                    Book(
                        id = "dup", source = BookSource.LIBRIVOX, title = "Dup",
                        author = "A", workKey = "WK",
                    ),
                ),
                hasMore = true,
            ),
        )
        viewModel.onQueryChanged("append")
        testScheduler.advanceUntilIdle()
        // Snapshot 1 of the append: a book already on screen (same workKey) +
        // a new one; pending non-empty. (Page 0 already settled above, so the
        // script is consumed by the append's stream only.)
        discoveryRepository.streamScript.addLast(
            streamSnapshot(
                books = listOf(
                    Book(
                        id = "dup", source = BookSource.LIBRIVOX, title = "Dup",
                        author = "A", workKey = "WK",
                    ),
                    book("new1"),
                ),
                pending = listOf(BookSource.INTERNET_ARCHIVE),
            ),
        )
        discoveryRepository.streamScript.addLast(
            streamSnapshot(
                books = listOf(book("new2")),
                pending = emptyList(),
            ),
        )
        discoveryRepository.holdAfterNextEmission()
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        // Mid-stream: the duplicate workKey never shows twice.
        assertEquals(
            listOf("keep1", "dup", "new1"),
            viewModel.uiState.value.books.map { it.id },
        )
        // Release: the final snapshot adds new2, dedupes keep1/dup.
        discoveryRepository.releaseStream()
        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf("keep1", "dup", "new1", "new2"),
            viewModel.uiState.value.books.map { it.id },
        )
    }

    @Test
    fun aNewQueryCancelsTheOldStreamAndNoStaleEmissionLands() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // let the init browse feed settle first
        viewModel.onQueryChanged("old query") // retires + cancels init; debounce queued
        discoveryRepository.streamScript.addLast(
            streamSnapshot(
                books = listOf(book("stale")),
                pending = listOf(BookSource.INTERNET_ARCHIVE),
            ),
        )
        discoveryRepository.holdAfterNextEmission()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("stale"), viewModel.uiState.value.books.map { it.id })

        // A new query: retires the session (generation bump + cancel) and
        // drops every emission of the old stream.
        viewModel.onQueryChanged("new query")
        discoveryRepository.releaseStream()
        testScheduler.advanceUntilIdle()
        assertEquals("new query", discoveryRepository.searchCalls.last().text)
        assertTrue(
            "no stale emission landed",
            viewModel.uiState.value.books.none { it.id == "stale" },
        )
    }

    @Test
    fun theInProgressLineShowsAndClears() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // let the init browse feed settle first
        viewModel.onQueryChanged("pending line") // retires + cancels init; debounce queued
        discoveryRepository.streamScript.addLast(
            streamSnapshot(
                books = listOf(book("p1")),
                pending = listOf(BookSource.INTERNET_ARCHIVE),
            ),
        )
        discoveryRepository.streamScript.addLast(
            streamSnapshot(books = emptyList(), pending = emptyList()),
        )
        discoveryRepository.holdAfterNextEmission()
        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf(BookSource.INTERNET_ARCHIVE),
            viewModel.uiState.value.pendingSources,
        )
        discoveryRepository.releaseStream()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingSources.isEmpty())
    }

    @Test
    fun theAllFailedErrorAppearsOnlyAtTheFinalEmission() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // let the init browse feed settle first
        viewModel.onQueryChanged("all fail") // retires + cancels init; debounce queued
        discoveryRepository.streamScript.addLast(
            streamSnapshot(
                books = listOf(book("survivor")),
                pending = listOf(BookSource.INTERNET_ARCHIVE),
                allFailed = true, // LIBRIVOX failed; IA still pending
            ),
        )
        discoveryRepository.streamScript.addLast(
            streamSnapshot(
                books = emptyList(),
                pending = emptyList(),
                allFailed = true,
            ),
        )
        discoveryRepository.holdAfterNextEmission()
        testScheduler.advanceUntilIdle()
        assertNull("mid-stream failures are not yet the final verdict", viewModel.uiState.value.errorKind)
        assertEquals(listOf("survivor"), viewModel.uiState.value.books.map { it.id })
        discoveryRepository.releaseStream()
        testScheduler.advanceUntilIdle()
        assertEquals(SearchErrorKind.GENERIC, viewModel.uiState.value.errorKind)
        assertEquals(SearchStatus.Error, viewModel.uiState.value.status)
    }

    @Test
    fun incompleteEmptySnapshotsNeverEnableLoadMoreUntilTheCompleteEmission() = runTest {
        // Review B1: the repository emits pending-empty-but-INCOMPLETE
        // snapshots (the last source's own snapshot precedes the entity
        // fan-out), then exactly ONE complete emission. The ViewModel keys
        // ALL final-only logic on `complete`: canLoadMore stays false and
        // landed cursors are not set until it lands.
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // the init browse feed settles first
        viewModel.onQueryChanged("shape") // retires + cancels init; debounce queued
        discoveryRepository.streamScript.addLast(
            streamSnapshot(books = listOf(book("s1")), pending = emptyList())
                .copy(hasMore = true, complete = false),
        )
        discoveryRepository.streamScript.addLast(
            streamSnapshot(books = listOf(book("s1")), pending = emptyList())
                .copy(hasMore = true, complete = true),
        )
        discoveryRepository.holdAfterNextEmission()
        testScheduler.advanceUntilIdle()
        assertFalse("incomplete snapshot: no load-more offer", viewModel.uiState.value.canLoadMore)
        discoveryRepository.releaseStream()
        testScheduler.advanceUntilIdle()
        assertTrue("the complete emission enables load-more", viewModel.uiState.value.canLoadMore)
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        // The load-more query carries the page (1) - cursors were landed by
        // the COMPLETE emission only.
        assertEquals(1, discoveryRepository.searchCalls.last().page)
    }

    @Test
    fun anEmptyIncompleteSnapshotKeepsTheLoadingShape() = runTest {
        // Review B4: an empty INCOMPLETE snapshot keeps the loading shape -
        // no "No results", no load-more offer; the screen shows the spinner
        // and the "Still searching" line carries the state.
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // the init browse feed settles first
        viewModel.onQueryChanged("empty stream") // retires + cancels init; debounce queued
        // The gap-window snapshot: EMPTY books, pendingSources momentarily
        // EMPTY (between the last source and the entity fan-out) but the page
        // INCOMPLETE - the real shape the review flagged. The trailing
        // emission is the complete one.
        discoveryRepository.streamScript.addLast(
            streamSnapshot(books = emptyList(), pending = emptyList())
                .copy(complete = false),
        )
        discoveryRepository.streamScript.addLast(
            streamSnapshot(books = emptyList(), pending = emptyList())
                .copy(complete = true),
        )
        discoveryRepository.holdAfterNextEmission()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.books.isEmpty())
        assertFalse("the incomplete page is not complete", viewModel.uiState.value.pageComplete)
        assertFalse(viewModel.uiState.value.canLoadMore)
        discoveryRepository.releaseStream()
        testScheduler.advanceUntilIdle()
        // The complete emission: the empty state becomes eligible.
        assertTrue(viewModel.uiState.value.pageComplete)
        assertTrue(viewModel.uiState.value.pendingSources.isEmpty())
        assertFalse(viewModel.uiState.value.canLoadMore)
    }

    // --- H16/F7.11: a cancelled search never writes Error ---

    @Test
    fun cancelledSearchNeverWritesError() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // the init browse feed settles

        // A text search that never returns: the ViewModel hangs inside it.
        discoveryRepository.hangNextSearch = true
        viewModel.onQueryChanged("first")
        testScheduler.advanceUntilIdle()
        assertEquals(SearchStatus.Loading, viewModel.uiState.value.status)

        // Typing more cancels the in-flight search; the cancellation must not
        // land in the error state (F7.0 review: flags reset, no Error write).
        viewModel.onQueryChanged("first and more")
        discoveryRepository.textPages.addLast(
            DiscoveryResults(books = listOf(book("b2"))),
        )
        testScheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.errorKind)
        assertTrue(viewModel.uiState.value.status != SearchStatus.Error)
        // The new query ran to completion.
        assertEquals("first and more", discoveryRepository.searchCalls.last().text)
        assertEquals(SearchStatus.Success, viewModel.uiState.value.status)
    }

    /**
     * F7.11 row (F7.10 review): a cancelled search never writes Error AND
     * never leaves the lane flags stuck. The cancelled call here is an
     * APPEND and a hung expansion - on pre-fix code the flags stayed true
     * after the replacement query completed.
     */
    @Test
    fun cancelledAppendAndExpansionResetTheirFlags() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // the init browse feed settles

        // Page 0 succeeds with more pages on offer.
        discoveryRepository.textPages.addLast(
            DiscoveryResults(books = (1..5).map { book("p0-$it") }, hasMore = true),
        )
        viewModel.onQueryChanged("q1")
        testScheduler.advanceUntilIdle()
        viewModel.onFocusChanged(DiscoveryFocus.BOOKS)

        // The page-1 append hangs in flight (isLoadingMore = true).
        discoveryRepository.hangNextSearch = true
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isLoadingMore)

        // New text cancels the append; the replacement page-0 run completes.
        viewModel.onQueryChanged("q1 more")
        discoveryRepository.textPages.addLast(
            DiscoveryResults(books = listOf(book("q1m"))),
        )
        testScheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.errorKind)
        assertEquals(SearchStatus.Success, viewModel.uiState.value.status)
        assertFalse("isLoadingMore reset after cancellation", viewModel.uiState.value.isLoadingMore)
        assertFalse(viewModel.uiState.value.expandedLoading)

        // A hung expansion is cancelled the same way (expansionJob).
        expandedDiscoveryRepository.works = listOf(work("OL1"))
        expandedDiscoveryRepository.hangNext = true
        viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED)
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.expandedLoading)

        viewModel.onQueryChanged("q2")
        discoveryRepository.textPages.addLast(
            DiscoveryResults(books = listOf(book("q2"))),
        )
        testScheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.errorKind)
        assertEquals(SearchStatus.Success, viewModel.uiState.value.status)
        assertFalse("expandedLoading reset after cancellation", viewModel.uiState.value.expandedLoading)
        assertTrue(viewModel.uiState.value.expandedWorks.isEmpty())
        // The text change already reset the mode (H18).
        assertEquals(DiscoveryMode.AVAILABLE, viewModel.uiState.value.discoveryMode)
    }

    // --- H18: expanded mode resets on a user text change ---

    @Test
    fun expandedModeResetsOnNewText() = runTest {
        viewModel = createViewModel()
        expandedDiscoveryRepository.works = listOf(work("OL1"))
        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("b1"))))
        viewModel.onQueryChanged("dune")
        testScheduler.advanceUntilIdle()

        viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED)
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoveryMode.EXPANDED, viewModel.uiState.value.discoveryMode)
        assertEquals(1, expandedDiscoveryRepository.calls.size)

        viewModel.onQueryChanged("different")
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoveryMode.AVAILABLE, viewModel.uiState.value.discoveryMode)
        assertTrue(viewModel.uiState.value.expandedWorks.isEmpty())
        assertTrue(viewModel.uiState.value.expandedFailed.not())
    }

    @Test
    fun closingTheSearchResetsTheExpandedMode() = runTest {
        viewModel = createViewModel()
        expandedDiscoveryRepository.works = listOf(work("OL1"))
        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("b1"))))
        viewModel.onQueryChanged("dune")
        testScheduler.advanceUntilIdle()
        viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED)
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoveryMode.EXPANDED, viewModel.uiState.value.discoveryMode)

        viewModel.closeSearch()
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoveryMode.AVAILABLE, viewModel.uiState.value.discoveryMode)
        assertTrue(viewModel.uiState.value.expandedWorks.isEmpty())
        assertEquals("", viewModel.uiState.value.query)
        // Back on the browse feed.
        assertEquals(SearchStatus.Success, viewModel.uiState.value.status)
    }

    // --- B10: rerunning an expanded saved search comes back expanded ---

    @Test
    fun expandedSavedSearchRerunsExpanded() = runTest {
        viewModel = createViewModel()
        expandedDiscoveryRepository.works = listOf(work("OL9"))
        viewModel.onRerunSavedQuery(
            SavedSearchQuery(text = "dune", discoveryMode = DiscoveryMode.EXPANDED),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoveryMode.EXPANDED, viewModel.uiState.value.discoveryMode)
        assertEquals("dune", viewModel.uiState.value.query)
        // The expansion actually ran for the restored query.
        assertEquals(1, expandedDiscoveryRepository.calls.size)
        assertEquals("dune", expandedDiscoveryRepository.calls.single().text)
        assertEquals(1, viewModel.uiState.value.expandedWorks.size)
    }

    // --- H19: focus resets on a blank query and when genre mode starts ---

    @Test
    fun focusResetsOnBlankQueryAndGenreMode() = runTest {
        viewModel = createViewModel()
        viewModel.onQueryChanged("something")
        testScheduler.advanceUntilIdle()
        viewModel.onFocusChanged(DiscoveryFocus.AUTHORS)
        assertEquals(DiscoveryFocus.AUTHORS, viewModel.uiState.value.focus)

        // Blank query resets.
        viewModel.onQueryChanged("")
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoveryFocus.ALL, viewModel.uiState.value.focus)

        // Genre mode start resets.
        viewModel.onQueryChanged("again")
        testScheduler.advanceUntilIdle()
        viewModel.onFocusChanged(DiscoveryFocus.SERIES)
        viewModel.onGenreToggled("Drama")
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoveryFocus.ALL, viewModel.uiState.value.focus)
        assertEquals(setOf("Drama"), viewModel.uiState.value.activeGenres)
    }

    // --- M34/M35: the saved-search round trip ---

    @Test
    fun saveCarriesNarrationFocusAndIaAudioType() = runTest {
        viewModel = createViewModel()
        viewModel.onNarrationFacetChanged(NarrationType.HUMAN)
        testScheduler.advanceUntilIdle()
        viewModel.onFocusChanged(DiscoveryFocus.BOOKS)
        viewModel.onIaAudioTypeSelected(IaAudioType.PODCASTS)
        testScheduler.advanceUntilIdle()
        viewModel.onQueryChanged("tolkien")
        testScheduler.advanceUntilIdle()

        viewModel.saveCurrentSearch("My search")
        testScheduler.advanceUntilIdle()
        val saved = savedSearchRepository.saved.value.single().query
        assertEquals("tolkien", saved.text)
        assertEquals(NarrationType.HUMAN, saved.narrationType)
        assertEquals(DiscoveryFocus.BOOKS, saved.focus)
        assertEquals(IaAudioType.PODCASTS, saved.iaAudioType)
    }

    @Test
    fun genreOnlySearchCanBeSaved() = runTest {
        viewModel = createViewModel()
        viewModel.onGenreToggled("Drama")
        testScheduler.advanceUntilIdle()
        viewModel.saveCurrentSearch("Drama lane")
        testScheduler.advanceUntilIdle()
        val saved = savedSearchRepository.saved.value.single().query
        assertTrue(saved.text.isEmpty())
        assertEquals(listOf("Drama"), saved.genres)
    }

    // --- M36: the load-more viewport guard ---

    @Test
    fun viewportLoadMoreRunsInBooksFocusOnly() = runTest {
        viewModel = createViewModel()
        val page0 = DiscoveryResults(
            books = (1..20).map { book("p0-$it") },
            hasMore = true,
        )
        val page1 = DiscoveryResults(
            books = (21..40).map { book("p1-$it") },
            hasMore = true,
        )
        discoveryRepository.textPages.addLast(page0)
        viewModel.onQueryChanged("query")
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoveryFocus.ALL, viewModel.uiState.value.focus)
        assertTrue(viewModel.uiState.value.canLoadMore)

        // The ALL preview never continues pages on its own.
        val callsInAll = discoveryRepository.searchCalls.size
        viewModel.onListViewportChanged(lastVisibleIndex = 40, totalItemsCount = 40)
        testScheduler.advanceUntilIdle()
        assertEquals(callsInAll, discoveryRepository.searchCalls.size)

        // BOOKS focus + viewport near the end continues.
        viewModel.onFocusChanged(DiscoveryFocus.BOOKS)
        discoveryRepository.textPages.addLast(page1)
        viewModel.onListViewportChanged(lastVisibleIndex = 30, totalItemsCount = 32)
        testScheduler.advanceUntilIdle()
        assertEquals(1, discoveryRepository.searchCalls.last().page)
        assertEquals(40, viewModel.uiState.value.books.size)
    }

    /**
     * F7.10 review (major 1): a page-0 run retires the previous query's
     * pagination offer - the viewport event during the in-flight load must
     * NOT cancel it and append a stale page.
     */
    @Test
    fun viewportDoesNotLoadMoreWhileAPageLoads() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // the init browse feed settles

        // A completed query leaves canLoadMore = true on the table.
        discoveryRepository.textPages.addLast(
            DiscoveryResults(books = (1..5).map { book("q1-$it") }, hasMore = true),
        )
        viewModel.onQueryChanged("q1")
        testScheduler.advanceUntilIdle()
        viewModel.onFocusChanged(DiscoveryFocus.BOOKS)
        assertTrue(viewModel.uiState.value.canLoadMore)

        // The next query hangs on page 0.
        discoveryRepository.hangNextSearch = true
        viewModel.onQueryChanged("q2")
        testScheduler.advanceUntilIdle()
        assertEquals(SearchStatus.Loading, viewModel.uiState.value.status)
        val callsWhileLoading = discoveryRepository.searchCalls.size

        // The stale offer must not fire: no page-1 append over the in-flight
        // page 0, and no stuck loading flag.
        viewModel.onListViewportChanged(lastVisibleIndex = 4, totalItemsCount = 5)
        testScheduler.advanceUntilIdle()
        assertEquals(callsWhileLoading, discoveryRepository.searchCalls.size)
        assertFalse(viewModel.uiState.value.isLoadingMore)

        // The page-0 load is superseded and completes normally on release.
        discoveryRepository.textPages.addLast(
            DiscoveryResults(books = listOf(book("q2-1")), hasMore = false),
        )
        viewModel.onQueryChanged("q2 released")
        testScheduler.advanceUntilIdle()
        assertEquals(SearchStatus.Success, viewModel.uiState.value.status)
    }

    /**
     * F7.10 review (major 2): the observer fires ONCE; the ViewModel
     * continues row-less appends by itself while under the cap, then retires
     * the offer behind the manual "Load more" action, which resets the cap.
     */
    @Test
    fun emptyAppendsStopAfterTheBound() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // the init browse feed settles
        val same = listOf(book("dup-1"), book("dup-2"))
        discoveryRepository.textPages.addLast(DiscoveryResults(books = same, hasMore = true))
        viewModel.onQueryChanged("query")
        testScheduler.advanceUntilIdle()
        viewModel.onFocusChanged(DiscoveryFocus.BOOKS)

        // One observer event: every page repeats the same books, so the
        // appends add no visible rows and the ViewModel continues itself up
        // to the bound.
        repeat(MAX_AUTO_CONTINUED_PAGES) {
            discoveryRepository.textPages.addLast(DiscoveryResults(books = same, hasMore = true))
        }
        viewModel.onListViewportChanged(lastVisibleIndex = 20, totalItemsCount = 22)
        testScheduler.advanceUntilIdle()

        val pages = discoveryRepository.searchCalls.filter { it.text.isNotBlank() }.map { it.page }
        assertEquals(listOf(0, 1, 2, 3), pages)
        assertTrue("cap hit retires the automatic offer", viewModel.uiState.value.loadMoreBlocked)
        // One more observer event changes nothing (the offer is retired).
        viewModel.onListViewportChanged(lastVisibleIndex = 20, totalItemsCount = 22)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(0, 1, 2, 3), discoveryRepository.searchCalls.filter { it.text.isNotBlank() }.map { it.page })

        // The manual action resets the cap and loads the next page.
        discoveryRepository.textPages.addLast(DiscoveryResults(books = same, hasMore = false))
        viewModel.onManualLoadMore()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(0, 1, 2, 3, 4), discoveryRepository.searchCalls.filter { it.text.isNotBlank() }.map { it.page })
        assertFalse(viewModel.uiState.value.loadMoreBlocked)
        assertFalse(viewModel.uiState.value.canLoadMore)
    }

    // --- F7.10: openWith resets the transient session ---

    @Test
    fun openWithResetsTransientScopeLanguageSortAndFocus() = runTest {
        viewModel = createViewModel()
        viewModel.onLanguageFacetChanged(LanguageFacetMode.SELECTED, listOf("de"))
        testScheduler.advanceUntilIdle()
        viewModel.onSortFacetChanged(DiscoverySort.TITLE)
        testScheduler.advanceUntilIdle()
        viewModel.onFocusChanged(DiscoveryFocus.AUTHORS)
        viewModel.onQueryChanged("stale")
        testScheduler.advanceUntilIdle()

        viewModel.openWith(query = "fresh query")
        testScheduler.advanceUntilIdle()
        val state = viewModel.uiState.value
        assertTrue(state.searchVisible)
        assertEquals("fresh query", state.query)
        assertEquals(LanguageFacetMode.PREFERRED, state.languageMode)
        assertTrue(state.languageSelected.isEmpty())
        assertEquals(DiscoverySort.RELEVANCE, state.sortFacet)
        assertEquals(DiscoveryFocus.ALL, state.focus)
        assertTrue(state.sourceScope.isEmpty())
        // The hand-off searched the new query, not the stale one.
        assertEquals("fresh query", discoveryRepository.searchCalls.last().text)
    }

    @Test
    fun disablingTheLastSourceCancelsAnInFlightInitialBrowse() = runTest {
        discoveryRepository.hangNextSearch = true
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        assertEquals(1, discoveryRepository.searchCalls.size)

        settingsRepository.state.value = settingsRepository.state.value.copy(
            enabledSources = emptyList(),
            discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT,
        )
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.zeroSourcesEnabled)
        assertEquals(SearchStatus.Success, viewModel.uiState.value.status)

        discoveryRepository.browsePages.addLast(DiscoveryResults(books = listOf(book("late"))))
        discoveryRepository.releaseHeldSearch()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.books.isEmpty())
        assertEquals(1, discoveryRepository.searchCalls.size)
    }

    @Test
    fun privateFindStaysScopedWhenFiltersClearAndASeparatePublicFindCanSearchAll() = runTest {
        viewModel = createViewModel()
        viewModel.openWith(query = "Private title", privateOrigin = true)
        viewModel.onClearFacets()
        viewModel.onSourceScopeReset()
        viewModel.onSourceSelected(BookSource.LIBRIVOX)
        viewModel.onSearchSubmitted()
        testScheduler.advanceUntilIdle()

        val privateQueries = discoveryRepository.searchCalls.filter { it.text == "Private title" }
        assertTrue(privateQueries.isNotEmpty())
        assertTrue(privateQueries.all { it.sources == listOf(BookSource.ABS_SERVER) })
        assertFalse("private text must not be suggested to a public search", "Private title" in viewModel.uiState.value.recentQueries)

        viewModel.openWith(query = "Public title")
        testScheduler.advanceUntilIdle()
        assertEquals("Public title", discoveryRepository.searchCalls.last().text)
        assertTrue(discoveryRepository.searchCalls.last().sources.isEmpty())
    }

    @Test
    fun approvedPrivateLookupHasOnePageAndRetryReturnsToPrivateScope() = runTest {
        viewModel = createViewModel()
        viewModel.openWith(query = "Private title", privateOrigin = true)
        testScheduler.advanceUntilIdle()

        viewModel.approvePrivateLookup("Old title", setOf(BookSource.LIBRIVOX))
        viewModel.approvePrivateLookup("Private title", emptySet())
        testScheduler.advanceUntilIdle()
        assertTrue(discoveryRepository.searchCalls.none { it.sources == listOf(BookSource.LIBRIVOX) })

        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("found")), hasMore = true))
        viewModel.approvePrivateLookup("Private title", setOf(BookSource.LIBRIVOX))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("found"), viewModel.uiState.value.books.map { it.id })
        assertFalse(viewModel.uiState.value.canLoadMore)
        viewModel.loadMore()
        viewModel.retry()
        testScheduler.advanceUntilIdle()

        val approved = discoveryRepository.searchCalls.filter { it.sources == listOf(BookSource.LIBRIVOX) }
        assertEquals(1, approved.size)
        assertEquals("Private title", approved.single().text)
        assertFalse(approved.single().includeEntities)
        assertEquals(listOf(BookSource.ABS_SERVER), discoveryRepository.searchCalls.last().sources)
    }

    @Test
    fun openWithGenreSelectsInsteadOfToggling() = runTest {
        viewModel = createViewModel()
        viewModel.openWith(genre = "Drama")
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("Drama"), viewModel.uiState.value.activeGenres)
        assertTrue(viewModel.uiState.value.searchVisible)

        // The same hand-off again: the genre stays SELECTED (the old toggle
        // path switched it off).
        viewModel.openWith(genre = "Drama")
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("Drama"), viewModel.uiState.value.activeGenres)
        assertEquals(
            listOf("Drama"),
            discoveryRepository.searchCalls.last().genres,
        )
    }

    // --- F7 re-check (a): an Expand tap during a page-0 load cannot race ---

    /**
     * The tap-time expansion is still in flight when the page-0 load it was
     * waiting for lands. The refresh must REPLACE it (cancel, then rerun):
     * pre-fix both expansions ran concurrently over the same text.
     */
    @Test
    fun expandTapDuringPage0LoadIsReplacedByTheRefreshNotRaced() = runTest {
        viewModel = createViewModel()
        settingsRepository.state.value =
            settingsRepository.state.value.copy(expansionDisclosureAccepted = true)
        testScheduler.advanceUntilIdle() // the init browse feed settles

        // The page-0 load for "slow" parks on a gate, in flight.
        discoveryRepository.hangNextSearch = true
        viewModel.onQueryChanged("slow")
        testScheduler.advanceUntilIdle()

        // Expand tapped mid-load: the tap-time expansion starts and parks.
        expandedDiscoveryRepository.works = listOf(work("OL1"))
        expandedDiscoveryRepository.gate = MutableStateFlow(false)
        viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED)
        testScheduler.advanceUntilIdle()
        assertEquals(1, expandedDiscoveryRepository.calls.size)
        assertTrue(viewModel.uiState.value.expandedLoading)

        // The load lands with results for the same text; the refresh hands
        // the expansion over: the parked tap-time run is cancelled first,
        // and the refresh's own run parks on the still-closed gate.
        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("b1"))))
        discoveryRepository.releaseHeldSearch()
        testScheduler.advanceUntilIdle()
        assertEquals(
            "the tap-time expansion was cancelled, not left running",
            1,
            expandedDiscoveryRepository.cancelledCalls.size,
        )
        // Open the gate: the refresh's expansion completes with the works.
        expandedDiscoveryRepository.gate?.value = true
        testScheduler.advanceUntilIdle()
        assertEquals(2, expandedDiscoveryRepository.calls.size)
        assertEquals(
            listOf(work("OL1").workKey),
            viewModel.uiState.value.expandedWorks.map { it.workKey },
        )
        assertFalse(viewModel.uiState.value.expandedLoading)
        assertEquals(SearchStatus.Success, viewModel.uiState.value.status)
    }

    // --- F7 re-check (c): the stale expectedText abort ---

    /**
     * The query moves on while the one-time disclosure dialog is open.
     * Accepting the stale dialog must abort the run for the OLD text:
     * nothing expands, no mode flip, no loading flag.
     */
    @Test
    fun disclosureAcceptAfterQueryChangeAbortsTheStaleExpansion() = runTest {
        viewModel = createViewModel()
        // The fake defaults to an accepted disclosure; the disclosure path
        // needs the one-time gate still closed.
        settingsRepository.state.value =
            settingsRepository.state.value.copy(expansionDisclosureAccepted = false)
        testScheduler.advanceUntilIdle() // the init browse feed settles

        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("b1"))))
        viewModel.onQueryChanged("first")
        testScheduler.advanceUntilIdle()

        viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED)
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showExpansionDisclosure)
        assertEquals(0, expandedDiscoveryRepository.calls.size)

        // The query changes while the dialog is open (the dialog itself
        // stays up - only the expansion is stale).
        viewModel.onQueryChanged("second")
        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("b2"))))
        testScheduler.advanceUntilIdle()
        assertEquals("second", viewModel.uiState.value.query)

        viewModel.onExpansionDisclosureAccept()
        testScheduler.advanceUntilIdle()
        assertEquals("no expansion ran for the stale text", 0, expandedDiscoveryRepository.calls.size)
        assertEquals(DiscoveryMode.AVAILABLE, viewModel.uiState.value.discoveryMode)
        assertTrue(viewModel.uiState.value.expandedWorks.isEmpty())
        assertFalse(viewModel.uiState.value.expandedLoading)
        assertFalse(viewModel.uiState.value.showExpansionDisclosure)
    }

    /** Same abort through the personal-scope confirmation dialog. */
    @Test
    fun scopeConfirmAfterQueryChangeAbortsTheStaleExpansion() = runTest {
        viewModel = createViewModel()
        // A personal-only scope: the single ABS server.
        settingsRepository.state.value = settingsRepository.state.value.copy(
            expansionDisclosureAccepted = true,
            enabledSources = listOf("ABS_SERVER"),
            absUrl = "http://server.local",
            absUsername = "reader",
        )
        testScheduler.advanceUntilIdle()

        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("b1"))))
        viewModel.onQueryChanged("first")
        testScheduler.advanceUntilIdle()

        viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED)
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showPrivateScopeConfirm)
        assertEquals(0, expandedDiscoveryRepository.calls.size)

        viewModel.onQueryChanged("second")
        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("b2"))))
        testScheduler.advanceUntilIdle()

        viewModel.onPrivateScopeConfirm()
        testScheduler.advanceUntilIdle()
        assertEquals("no expansion ran for the stale text", 0, expandedDiscoveryRepository.calls.size)
        assertEquals(DiscoveryMode.AVAILABLE, viewModel.uiState.value.discoveryMode)
        assertFalse(viewModel.uiState.value.expandedLoading)
        assertFalse(viewModel.uiState.value.showPrivateScopeConfirm)
    }

    /**
     * Switching back to AVAILABLE while the expansion is still in flight
     * cancels expansionJob (the one-action return, design 5.4): the parked
     * run ends cancelled, nothing lands, and the loading flag clears. Pre-fix
     * the branch left the expansion running under a mode the user had
     * already left.
     */
    @Test
    fun availableModeSelectionCancelsTheInFlightExpansion() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // the init browse feed settles

        // The page-0 run for the query lands; its expansion parks on a
        // closed gate, in flight.
        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("b1"))))
        viewModel.onQueryChanged("q1")
        testScheduler.advanceUntilIdle()
        expandedDiscoveryRepository.works = listOf(work("OL1"))
        expandedDiscoveryRepository.gate = MutableStateFlow(false)
        viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED)
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoveryMode.EXPANDED, viewModel.uiState.value.discoveryMode)
        assertEquals(1, expandedDiscoveryRepository.calls.size)
        assertTrue(viewModel.uiState.value.expandedLoading)

        // Back to AVAILABLE: the in-flight expansion is cancelled at once.
        viewModel.onDiscoveryModeSelected(DiscoveryMode.AVAILABLE)
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoveryMode.AVAILABLE, viewModel.uiState.value.discoveryMode)
        assertFalse("expandedLoading reset after cancellation", viewModel.uiState.value.expandedLoading)
        assertTrue(viewModel.uiState.value.expandedWorks.isEmpty())
        assertFalse(viewModel.uiState.value.expandedFailed)
        assertEquals(
            "the parked run ended cancelled, not completed",
            1,
            expandedDiscoveryRepository.cancelledCalls.size,
        )
    }

    // --- F7.11: stale results dropped; the browse sort across pages ---

    /**
     * A replaced search's call completes only after its job is gone - and
     * even then nothing lands: the released stale result never overwrites
     * the newer lane, and the unwind leaves no flag behind.
     */
    @Test
    fun releasedStaleSearchResultNeverLands() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle() // the init browse feed settles

        // The "first" search parks on a gate, in flight.
        discoveryRepository.hangNextSearch = true
        viewModel.onQueryChanged("first")
        testScheduler.advanceUntilIdle()

        // The newer query replaces it and lands its own result.
        viewModel.onQueryChanged("second")
        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("b-second"))))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("b-second"), viewModel.uiState.value.books.map { it.id })

        // The stale call is released afterwards: no stale book, no Error,
        // no stuck flag.
        discoveryRepository.textPages.addLast(DiscoveryResults(books = listOf(book("b-first"))))
        discoveryRepository.releaseHeldSearch()
        testScheduler.advanceUntilIdle()
        assertEquals(
            "the stale result never overwrites the newer lane",
            listOf("b-second"),
            viewModel.uiState.value.books.map { it.id },
        )
        assertNull(viewModel.uiState.value.errorKind)
        assertEquals(SearchStatus.Success, viewModel.uiState.value.status)
        assertFalse(viewModel.uiState.value.isLoadingMore)
    }

    /**
     * The persisted browse sort (TITLE) applies over the MERGED pages: the
     * appended page re-sorts with page 0, so the display order is title-
     * sorted across both pages, not page-major.
     */
    @Test
    fun titleSortAppliesAcrossAppendedPages() = runTest {
        viewModel = createViewModel()
        settingsRepository.state.value =
            settingsRepository.state.value.copy(browseSort = BrowseSort.TITLE)
        testScheduler.advanceUntilIdle()

        // Page 0 then page 1, titles deliberately out of order across pages.
        discoveryRepository.browsePages.addLast(
            DiscoveryResults(books = listOf(book("m"), book("a")), hasMore = true),
        )
        viewModel.onQueryChanged("")
        testScheduler.advanceUntilIdle()
        viewModel.onFocusChanged(DiscoveryFocus.BOOKS)
        assertEquals(listOf("a", "m"), viewModel.uiState.value.displayBooks().map { it.id })

        discoveryRepository.browsePages.addLast(
            DiscoveryResults(books = listOf(book("z"), book("b")), hasMore = false),
        )
        viewModel.onListViewportChanged(lastVisibleIndex = 4, totalItemsCount = 4)
        testScheduler.advanceUntilIdle()
        assertEquals(
            "the merged pages sort by title across page boundaries",
            listOf("a", "b", "m", "z"),
            viewModel.uiState.value.displayBooks().map { it.id },
        )
    }

    // --- Canonical genre execution (openWith(canonicalGenreId) / toggles / save) ---

    @Test
    fun openWithCanonicalGenreSelectsInsteadOfToggling() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        viewModel.openWith(canonicalGenreId = "fantasy_scifi")
        testScheduler.advanceUntilIdle()

        assertEquals(setOf("fantasy_scifi"), viewModel.uiState.value.activeCanonicalGenreIds)
        assertTrue(viewModel.uiState.value.activeGenres.isEmpty())
        assertEquals("", viewModel.uiState.value.query)
        assertTrue(viewModel.uiState.value.searchVisible)
        val first = discoveryRepository.searchCalls.last()
        assertEquals(listOf("fantasy_scifi"), first.canonicalGenreIds)
        assertTrue(first.genres.isEmpty())
        assertTrue(first.text.isBlank())

        // Same hand-off again: stays SELECTED and re-runs (never toggles off).
        viewModel.openWith(canonicalGenreId = "fantasy_scifi")
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("fantasy_scifi"), viewModel.uiState.value.activeCanonicalGenreIds)
        val second = discoveryRepository.searchCalls.last()
        assertEquals(listOf("fantasy_scifi"), second.canonicalGenreIds)
        assertTrue(second.genres.isEmpty())
        assertTrue(second.text.isBlank())

        viewModel.onQueryChanged("dune")
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())
        testScheduler.advanceUntilIdle()

        viewModel.openWith(canonicalGenreId = "fantasy_scifi")
        testScheduler.advanceUntilIdle()
        viewModel.closeSearch()
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())
        testScheduler.advanceUntilIdle()
    }

    @Test
    fun canonicalAndLegacyGenreModesNeverMix() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        viewModel.onGenreToggled("Drama")
        testScheduler.advanceUntilIdle()
        viewModel.onCanonicalGenreToggled("fantasy_scifi")
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("fantasy_scifi"), viewModel.uiState.value.activeCanonicalGenreIds)
        assertTrue(viewModel.uiState.value.activeGenres.isEmpty())
        assertEquals(1, viewModel.uiState.value.activeFacetCount())

        viewModel.onGenreToggled("Classics")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())
        assertEquals(setOf("Classics"), viewModel.uiState.value.activeGenres)

        viewModel.onCanonicalGenreToggled("classics")
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("classics"), viewModel.uiState.value.activeCanonicalGenreIds)
        assertTrue(viewModel.uiState.value.activeGenres.isEmpty())
        assertEquals(1, viewModel.uiState.value.activeFacetCount())

        // Toggling the canonical ID off returns to browse.
        viewModel.onCanonicalGenreToggled("classics")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())
        assertEquals(0, viewModel.uiState.value.activeFacetCount())

        viewModel.openWith(canonicalGenreId = "fantasy_scifi")
        testScheduler.advanceUntilIdle()
        viewModel.openWith(genre = "Drama")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())
        assertEquals(setOf("Drama"), viewModel.uiState.value.activeGenres)
        assertEquals(listOf("Drama"), discoveryRepository.searchCalls.last().genres)
        assertTrue(discoveryRepository.searchCalls.last().canonicalGenreIds.isEmpty())

        viewModel.openWith(canonicalGenreId = "fantasy_scifi")
        testScheduler.advanceUntilIdle()
        viewModel.openWith(query = "tolkien")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())
        assertTrue(discoveryRepository.searchCalls.last().canonicalGenreIds.isEmpty())

        viewModel.openWith(canonicalGenreId = "fantasy_scifi")
        testScheduler.advanceUntilIdle()
        viewModel.onSourceSelected(BookSource.LIBRIVOX)
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())
    }

    @Test
    fun canonicalGenreOnlySearchSavesAndRerunsAsCanonical() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        viewModel.onCanonicalGenreToggled("fantasy_scifi")
        testScheduler.advanceUntilIdle()
        viewModel.saveCurrentSearch("Fantasy & SF")
        testScheduler.advanceUntilIdle()

        val saved = savedSearchRepository.saved.value.single().query
        assertEquals(listOf("fantasy_scifi"), saved.canonicalGenreIds)
        assertTrue(saved.genres.isEmpty())
        assertTrue(saved.text.isEmpty())

        viewModel.onQueryChanged("other text")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())

        viewModel.onRerunSavedQuery(saved)
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("fantasy_scifi"), viewModel.uiState.value.activeCanonicalGenreIds)
        assertTrue(viewModel.uiState.value.activeGenres.isEmpty())
        val rerun = discoveryRepository.searchCalls.last()
        assertEquals(listOf("fantasy_scifi"), rerun.canonicalGenreIds)
        assertTrue(rerun.genres.isEmpty())
        assertTrue(rerun.text.isBlank())
    }

    @Test
    fun loadMoreContinuesLandedCanonicalGenreQuery() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        discoveryRepository.browsePages.addLast(
            DiscoveryResults(books = listOf(book("p0")), hasMore = true),
        )
        discoveryRepository.browsePages.addLast(
            DiscoveryResults(books = listOf(book("p1")), hasMore = false),
        )
        viewModel.openWith(canonicalGenreId = "fantasy_scifi")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.canLoadMore)

        viewModel.loadMore()
        testScheduler.advanceUntilIdle()

        val appended = discoveryRepository.searchCalls.last()
        assertEquals(1, appended.page)
        assertEquals(listOf("fantasy_scifi"), appended.canonicalGenreIds)
        assertTrue(appended.genres.isEmpty())
    }

    @Test
    fun landingPageTransitionsThroughSearchCategoriesAndBack() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoverPage.LANDING, viewModel.uiState.value.page)

        viewModel.onQueryChanged("dune")
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)

        viewModel.backToLanding()
        assertEquals(DiscoverPage.LANDING, viewModel.uiState.value.page)
        assertEquals("", viewModel.uiState.value.query)
        assertEquals(SearchStatus.Idle, viewModel.uiState.value.status)

        viewModel.openCategories()
        assertEquals(DiscoverPage.CATEGORIES, viewModel.uiState.value.page)

        viewModel.openWith(canonicalGenreId = "fantasy_scifi")
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("fantasy_scifi"), viewModel.uiState.value.activeCanonicalGenreIds)

        viewModel.backToLanding()
        assertEquals(DiscoverPage.LANDING, viewModel.uiState.value.page)
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())
    }

    @Test
    fun backToLandingRecordsRecentWithoutLaunchingBrowseReload() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        viewModel.onQueryChanged("tolkien")
        testScheduler.advanceUntilIdle()
        val callsBefore = discoveryRepository.searchCalls.size

        viewModel.backToLanding()
        testScheduler.advanceUntilIdle()

        assertEquals(DiscoverPage.LANDING, viewModel.uiState.value.page)
        assertEquals("tolkien", viewModel.uiState.value.recentQueries.firstOrNull())
        assertEquals(callsBefore, discoveryRepository.searchCalls.size)
    }

    @Test
    fun entityBrowseOpenAndSubmitEntersResultsWithKindFocus() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        viewModel.openEntityBrowse(EntityBrowseKind.SERIES)
        assertEquals(DiscoverPage.ENTITY_BROWSE, viewModel.uiState.value.page)
        assertEquals(EntityBrowseKind.SERIES, viewModel.uiState.value.entityBrowseKind)

        viewModel.openEntityBrowseResults(EntityBrowseKind.SERIES, "  Stormlight  ")
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)
        assertEquals(null, viewModel.uiState.value.entityBrowseKind)
        assertEquals("Stormlight", viewModel.uiState.value.query)
        assertEquals(DiscoveryFocus.SERIES, viewModel.uiState.value.focus)
        testScheduler.advanceUntilIdle()
        assertEquals("Stormlight", discoveryRepository.searchCalls.last().text)
    }

    @Test
    fun canonicalToggleAndSavedRerunDriveResults() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        viewModel.onCanonicalGenreToggled("classics")
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)
        viewModel.onCanonicalGenreToggled("classics")
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)

        viewModel.backToLanding()
        viewModel.onRerunSavedQuery(SavedSearchQuery(text = "brandon"))
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)
    }

    @Test
    fun clearFacetsClearsGenreSelectionsToo() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        viewModel.openWith(canonicalGenreId = "classics")
        testScheduler.advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.activeFacetCount())

        viewModel.onClearFacets()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())
        assertTrue(viewModel.uiState.value.activeGenres.isEmpty())
        assertEquals(0, viewModel.uiState.value.activeFacetCount())
    }

    // --- Discover v2 R1: scoped See-all navigation and landing reset ---

    @Test
    fun openWithScopedSourcesLandsOnResultsAndClearsNavigationFacets() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        viewModel.onDurationFacetChanged(DurationFacet.SHORT)
        viewModel.onListeningFacetChanged(ListeningFacet.COMPLETED)
        viewModel.onNarrationFacetChanged(NarrationType.HUMAN)
        viewModel.onIaAudioTypeSelected(IaAudioType.PODCASTS)
        testScheduler.advanceUntilIdle()
        assertEquals(DiscoverPage.LANDING, viewModel.uiState.value.page)

        viewModel.openWith(scopedSources = listOf(BookSource.LIBRIVOX))
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)
        testScheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(DurationFacet.ANY, state.durationFacet)
        assertEquals(ListeningFacet.ANY, state.listeningFacet)
        assertNull(state.narrationFacet)
        assertEquals(IaAudioType.ALL, state.iaAudioType)
        assertTrue(state.searchVisible)
        val query = discoveryRepository.searchCalls.last()
        assertEquals(listOf(BookSource.LIBRIVOX), query.sources)
        assertEquals(DurationFacet.ANY, query.duration)
        assertTrue(query.text.isBlank())
    }

    @Test
    fun openDurationResultsRunsOneScopedQueryAndBackClearsItsFacets() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        val callsBefore = discoveryRepository.searchCalls.size

        viewModel.openDurationResults(DurationFacet.SHORT, listOf(BookSource.LIBRIVOX))
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)
        testScheduler.advanceUntilIdle()

        assertEquals(callsBefore + 1, discoveryRepository.searchCalls.size)
        val state = viewModel.uiState.value
        assertEquals(DurationFacet.SHORT, state.durationFacet)
        assertEquals(listOf(BookSource.LIBRIVOX), state.sourceScope)
        assertTrue(state.searchVisible)
        val query = discoveryRepository.searchCalls.last()
        assertEquals(DurationFacet.SHORT, query.duration)
        assertEquals(listOf(BookSource.LIBRIVOX), query.sources)
        assertTrue(query.text.isBlank())

        viewModel.backToLanding()
        testScheduler.advanceUntilIdle()
        val landing = viewModel.uiState.value
        assertEquals(DiscoverPage.LANDING, landing.page)
        assertEquals(0, landing.activeFacetCount())
        assertTrue(landing.sourceScope.isEmpty())
        assertEquals(DurationFacet.ANY, landing.durationFacet)
        assertEquals("landing return does not reload", callsBefore + 1, discoveryRepository.searchCalls.size)
    }

    @Test
    fun backToLandingClearsEveryTransientNavigationFacet() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        viewModel.onLanguageFacetChanged(LanguageFacetMode.SELECTED, listOf("de"))
        viewModel.onSourceSelected(BookSource.AKNINGA)
        viewModel.onDurationFacetChanged(DurationFacet.LONG)
        viewModel.onListeningFacetChanged(ListeningFacet.IN_PROGRESS)
        viewModel.onNarrationFacetChanged(NarrationType.HUMAN)
        viewModel.onSortFacetChanged(DiscoverySort.TITLE)
        viewModel.onIaAudioTypeSelected(IaAudioType.PODCASTS)
        viewModel.onFocusChanged(DiscoveryFocus.AUTHORS)
        viewModel.onCanonicalGenreToggled("classics")
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.activeFacetCount() > 0)

        val callsBefore = discoveryRepository.searchCalls.size
        viewModel.backToLanding()
        testScheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(DiscoverPage.LANDING, state.page)
        assertEquals(LanguageFacetMode.PREFERRED, state.languageMode)
        assertTrue(state.languageSelected.isEmpty())
        assertTrue(state.sourceScope.isEmpty())
        assertEquals(DurationFacet.ANY, state.durationFacet)
        assertEquals(ListeningFacet.ANY, state.listeningFacet)
        assertNull(state.narrationFacet)
        assertEquals(DiscoverySort.RELEVANCE, state.sortFacet)
        assertEquals(IaAudioType.ALL, state.iaAudioType)
        assertEquals(DiscoveryFocus.ALL, state.focus)
        assertTrue(state.activeGenres.isEmpty())
        assertTrue(state.activeCanonicalGenreIds.isEmpty())
        assertEquals(0, state.activeFacetCount())
        assertEquals(callsBefore, discoveryRepository.searchCalls.size)
    }

    @Test
    fun submittedSearchAfterScopedSeeAllDoesNotRetainItsScope() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        viewModel.openWith(scopedSources = listOf(BookSource.AKNINGA))
        testScheduler.advanceUntilIdle()
        viewModel.backToLanding()

        viewModel.onQueryChanged("unscoped query")
        viewModel.onSearchSubmitted()
        testScheduler.advanceUntilIdle()

        val query = discoveryRepository.searchCalls.last()
        assertEquals("unscoped query", query.text)
        assertTrue(query.sources.isEmpty())
        assertEquals(DurationFacet.ANY, query.duration)
    }

    @Test
    fun openCanonicalGenresRunsOneDeterministicallyOrderedScopedQuery() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        val callsBefore = discoveryRepository.searchCalls.size
        val scope = listOf(BookSource.LIBRIVOX, BookSource.AKNINGA, BookSource.KNIGAVUHE)

        viewModel.openCanonicalGenres(setOf("humor", "drama_comedy"), scopedSources = scope)
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)
        testScheduler.advanceUntilIdle()

        assertEquals(callsBefore + 1, discoveryRepository.searchCalls.size)
        val state = viewModel.uiState.value
        assertEquals(setOf("drama_comedy", "humor"), state.activeCanonicalGenreIds)
        assertTrue(state.activeGenres.isEmpty())
        assertTrue(state.query.isEmpty())
        assertTrue(state.externalListings.isEmpty())
        assertTrue(state.externalOutcomes.isEmpty())
        val query = discoveryRepository.searchCalls.last()
        assertEquals(listOf("drama_comedy", "humor"), query.canonicalGenreIds)
        assertEquals(scope, query.sources)
        assertTrue(query.text.isBlank())
        assertEquals(0, query.page)
    }

    @Test
    fun emptySeeAllSelectionsDelegateToScopedBrowse() = runTest {
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()

        var callsBefore = discoveryRepository.searchCalls.size
        viewModel.openDurationResults(DurationFacet.ANY, listOf(BookSource.LIBRIVOX))
        testScheduler.advanceUntilIdle()
        assertEquals(callsBefore + 1, discoveryRepository.searchCalls.size)
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)
        assertEquals(DurationFacet.ANY, viewModel.uiState.value.durationFacet)
        assertEquals(listOf(BookSource.LIBRIVOX), discoveryRepository.searchCalls.last().sources)

        callsBefore = discoveryRepository.searchCalls.size
        viewModel.openCanonicalGenres(setOf("", "  "), scopedSources = listOf(BookSource.AKNINGA))
        testScheduler.advanceUntilIdle()
        assertEquals(callsBefore + 1, discoveryRepository.searchCalls.size)
        assertEquals(DiscoverPage.RESULTS, viewModel.uiState.value.page)
        assertTrue(viewModel.uiState.value.activeCanonicalGenreIds.isEmpty())
        assertEquals(listOf(BookSource.AKNINGA), discoveryRepository.searchCalls.last().sources)
        assertTrue(discoveryRepository.searchCalls.last().canonicalGenreIds.isEmpty())
    }

    @Test
    fun mappedSourcesForCanonicalIdsUnionsCoverageInEnabledOrder() {
        val enabled = listOf(BookSource.LIBRIVOX, BookSource.AKNINGA, BookSource.KNIGAVUHE)
        assertEquals(
            enabled,
            mappedSourcesForCanonicalIds(setOf("drama_comedy", "humor"), enabled),
        )
        assertEquals(
            listOf(BookSource.LIBRIVOX, BookSource.AKNINGA),
            mappedSourcesForCanonicalIds(
                setOf("drama_comedy", "humor"),
                listOf(BookSource.LIBRIVOX, BookSource.AKNINGA),
            ),
        )
        assertEquals(
            listOf(BookSource.LIBRIVOX),
            mappedSourcesForCanonicalIds(setOf("drama_comedy"), enabled),
        )
    }

    @Test
    fun internalSeeAllNavigationRetiresExternalSearchWithoutCallingProviders() = runTest {
        val provider = RecordingExternalProvider()
        val orchestrator = org.readaloud.app.data.repository.ExternalSearchOrchestrator(
            providers = setOf(provider),
            observations = org.readaloud.app.data.repository.RoomProviderObservationRepository(
                FakeObservationDao(),
                org.readaloud.app.util.DiscoveryClock { 0L },
            ),
            json = kotlinx.serialization.json.Json,
        )
        viewModel = createViewModel(orchestrator)
        testScheduler.advanceUntilIdle()
        val navigations = listOf<Pair<String, SearchViewModel.() -> Unit>>(
            "openWith" to { openWith(scopedSources = listOf(BookSource.LIBRIVOX)) },
            "openDurationResults" to {
                openDurationResults(DurationFacet.SHORT, listOf(BookSource.LIBRIVOX))
            },
            "openCanonicalGenres" to {
                openCanonicalGenres(setOf("drama_comedy", "humor"), scopedSources = listOf(BookSource.LIBRIVOX))
            },
        )

        for ((name, navigate) in navigations) {
            viewModel.onQueryChanged("stale $name")
            viewModel.onSearchSubmitted()
            testScheduler.advanceUntilIdle()
            assertTrue("$name disclosure precondition", viewModel.uiState.value.externalDisclosureVisible)
            assertTrue("$name outcomes precondition", viewModel.uiState.value.externalOutcomes.isNotEmpty())

            viewModel.navigate()
            testScheduler.advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse("$name clears disclosure", state.externalDisclosureVisible)
            assertTrue("$name clears listings", state.externalListings.isEmpty())
            assertTrue("$name clears outcomes", state.externalOutcomes.isEmpty())
            assertTrue("$name never queries external providers", provider.searchCalls.isEmpty())
        }
    }
}
