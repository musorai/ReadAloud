// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.imports.LibraryAudioOption
import org.readaloud.app.data.imports.libraryDigest
import org.readaloud.app.data.imports.libraryPersonalOrigin
import org.readaloud.app.data.local.db.dao.EnrichmentDao
import org.readaloud.app.data.local.db.entity.EnrichmentEntity
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.local.prefs.baselineKey
import org.readaloud.app.data.remote.enrichment.OpenLibraryApi
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.ExpandedDiscoveryResults
import org.readaloud.app.domain.model.EntityBooksPage
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.EntitySearchResults
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.SavedSearch
import org.readaloud.app.domain.model.SavedSearchQuery
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.ExpandedDiscoveryRepository
import org.readaloud.app.domain.repository.SavedSearchRepository
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.MapProviderObservationRepo
import org.readaloud.app.testing.RecordingExternalChartsLoader
import org.readaloud.app.testing.RecordingLiveLookup
import org.readaloud.app.testing.TestSettingsRepository
import org.readaloud.app.testing.testDetailRatingsController
import org.readaloud.app.ui.screens.search.SearchExpansionController
import org.readaloud.app.ui.screens.search.SearchSession
import org.readaloud.app.ui.screens.search.SearchStatus
import org.readaloud.app.ui.screens.search.SearchUiState
import org.readaloud.app.ui.screens.search.SearchViewModel
import retrofit2.Retrofit

@OptIn(ExperimentalCoroutinesApi::class)
class Phase0PrivacyPartitionTest {
    private class FakeEnrichmentDao : EnrichmentDao {
        override fun observe(bookKey: String): Flow<EnrichmentEntity?> = flow { emit(null) }
        override suspend fun get(bookKey: String): EnrichmentEntity? = null
        override suspend fun upsert(record: EnrichmentEntity) = Unit
    }

    private class RecordingDiscovery : DiscoveryRepository {
        val searchCalls = mutableListOf<DiscoveryQuery>()
        override suspend fun search(query: DiscoveryQuery): DiscoveryResults {
            searchCalls += query
            return DiscoveryResults()
        }
        override suspend fun enabledSources(): List<BookSource> = emptyList()
    }

    private class RecordingExpansion : ExpandedDiscoveryRepository {
        val calls = mutableListOf<DiscoveryQuery>()
        override suspend fun expand(
            query: DiscoveryQuery,
            available: DiscoveryResults,
            confirmedPrivateScope: Boolean,
        ): ExpandedDiscoveryResults {
            calls += query
            return ExpandedDiscoveryResults()
        }
    }

    private object NoopBooks : BookRepository {
        override suspend fun search(query: SearchQuery) = SourcePage(books = emptyList())
        override suspend fun getNewReleases(source: BookSource, page: Int, languageOverride: List<String>?) =
            SourcePage(books = emptyList())
        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails = error("unused")
        override fun getBookmarks(): Flow<List<Book>> = MutableStateFlow(emptyList())
        override suspend fun setBookmarked(book: Book, bookmarked: Boolean) = Unit
        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? = null
        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? = null
    }

    private object NoopSavedSearches : SavedSearchRepository {
        private val saved = MutableStateFlow<List<SavedSearch>>(emptyList())
        override fun observeSavedSearches(): Flow<List<SavedSearch>> = saved
        override fun observePinned(): Flow<List<SavedSearch>> = saved
        override suspend fun get(id: String): SavedSearch? = null
        override suspend fun save(name: String, query: SavedSearchQuery): SavedSearch = error("unused")
        override suspend fun update(saved: SavedSearch) = Unit
        override suspend fun delete(id: String) = Unit
        override suspend fun setPinned(id: String, pinned: Boolean) = Unit
    }

    private object NoopEntities : EntitySearchRepository {
        override fun supports(source: BookSource) = false
        override suspend fun search(query: String, source: BookSource) = EntitySearchResults()
        override suspend fun booksFor(target: EntityRefTarget) = EntityBooksPage()
        override suspend fun genreSuggestions(source: BookSource): List<String> = emptyList()
    }

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    @Test
    fun privateBrowsingMakesZeroExternalLookupCalls() = runTest {
        val settings = TestSettingsRepository(
            AppSettings(
                absUrl = "https://private.example",
                absUsername = "alice",
                absLibraryId = "library-a",
                enabledSources = listOf(BookSource.ABS_SERVER.name, BookSource.LITRES.name),
                enrichmentEnabled = true,
                expansionDisclosureAccepted = false,
            ),
        )
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(Json { ignoreUnknownKeys = true }.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(OpenLibraryApi::class.java)
        val enrichment = EnrichmentRepositoryImpl(api, FakeEnrichmentDao(), settings)
        val book = Book("private-1", BookSource.ABS_SERVER, "Private title", "Private author")

        assertNull(enrichment.lookup(book))
        assertEquals(0, server.requestCount)

        val live = RecordingLiveLookup()
        val charts = RecordingExternalChartsLoader()
        val ratings = testDetailRatingsController(
            settings = settings,
            observations = MapProviderObservationRepo(),
            profileStore = DiscoveryProfileStore(InMemoryPreferencesDataStore()),
            charts = charts,
            live = live,
        )
        ratings.refreshLiveForBook(
            book,
            "US",
            extraCandidates = listOf(
                SourceRatingEntry(
                    providerId = ExternalProviderId.AUDIBLE.name,
                    storefront = "US",
                    label = "Audible",
                    rating = AttributedRating("Audible", 4.5, 5.0, 10, RatingScope.RECORDING),
                    title = book.title,
                    author = book.author,
                    listingId = "B0TEST0001",
                ),
            ),
        )
        assertTrue(live.audibleCalls.isEmpty())
        assertTrue(live.litresCalls.isEmpty())
        assertTrue(charts.ratingCalls.isEmpty())

        val discovery = RecordingDiscovery()
        val session = SearchSession(discovery, NoopEntities, settings)
        val inconsistentPrivateState = SearchUiState(
            privateOrigin = true,
            sourceScope = listOf(BookSource.LIBRIVOX),
            query = book.title,
        )
        val query = session.baseQuery(inconsistentPrivateState, text = book.title)
        assertTrue("a public scope must never satisfy a private-origin query", query.sources.isEmpty())

        val viewModel = SearchViewModel(
            bookRepository = NoopBooks,
            settingsRepository = settings,
            savedSearchRepository = NoopSavedSearches,
            entitySearchRepository = NoopEntities,
            discoveryRepository = discovery,
            expandedDiscoveryRepository = RecordingExpansion(),
            externalSearchOrchestrator = ExternalSearchOrchestrator(
                providers = emptySet(),
                observations = MapProviderObservationRepo(),
                json = Json,
            ),
        )
        testScheduler.advanceUntilIdle()
        discovery.searchCalls.clear()
        val stateField = SearchViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(viewModel) as MutableStateFlow<SearchUiState>
        mutableState.value = inconsistentPrivateState
        viewModel.retry()
        testScheduler.advanceUntilIdle()
        assertTrue("closed private discovery must not fan out", discovery.searchCalls.isEmpty())
        assertEquals(SearchStatus.Success, viewModel.uiState.value.status)
        assertTrue(viewModel.uiState.value.pageComplete)
        assertNull(viewModel.uiState.value.errorKind)

        val expansion = RecordingExpansion()
        SearchExpansionController(mutableState, session, settings, expansion)
            .runExpansion(confirmedPrivateScope = true, expectedText = book.title)
        assertTrue("closed private expansion must not call OpenLibrary", expansion.calls.isEmpty())
        assertFalse(mutableState.value.expandedLoading)
        assertFalse(mutableState.value.expandedFailed)
    }

    @Test
    fun accountSwitchDoesNotReusePrivateCacheOrBaseline() {
        val accountA = AppSettings(
            absUrl = "https://private.example",
            absUsername = "alice",
            absLibraryId = "library-a",
            enabledSources = listOf(BookSource.ABS_SERVER.name, BookSource.LIBRIVOX.name),
        )
        val accountAlias = accountA.copy(
            absUrl = " https://private.example/ ",
            absUsername = " alice ",
            absLibraryId = " library-a ",
        )
        val accountB = accountA.copy(absUrl = "https://other.example", absUsername = "bob")

        val originA = libraryPersonalOrigin(accountA)
        assertEquals("the same normalized account must retain its cache", originA, libraryPersonalOrigin(accountAlias))
        assertNotEquals(originA, libraryPersonalOrigin(accountB))
        val privateOption = LibraryAudioOption(
            id = "private-1",
            source = BookSource.ABS_SERVER,
            title = "Private title",
            narrator = null,
            account = originA,
        )
        assertTrue(privateOption.matchesAccount(accountA))
        assertFalse(privateOption.matchesAccount(accountB))
        assertFalse(privateOption.copy(account = null).matchesAccount(accountA))

        val legacySettings = accountA.copy(absUsername = "")
        val legacyOrigin = libraryPersonalOrigin(legacySettings)
        assertNotNull(legacyOrigin)
        assertEquals(libraryDigest("https://private.example", "", "library-a"), legacyOrigin)
        assertNotEquals(originA, legacyOrigin)
        val legacyOption = privateOption.copy(account = legacyOrigin)
        assertTrue(legacyOption.matchesAccount(legacySettings))
        assertFalse(legacyOption.matchesAccount(accountA))

        val baselineA = baselineKey(BookSource.ABS_SERVER, accountA)
        assertNotNull(baselineA)
        assertEquals(baselineA, baselineKey(BookSource.ABS_SERVER, accountAlias))
        assertNotEquals(baselineA, baselineKey(BookSource.ABS_SERVER, accountB))
        assertNotEquals("legacy private rows must not become an account baseline", baselineKey(BookSource.ABS_SERVER), baselineA)
        assertNull(baselineKey(BookSource.ABS_SERVER, accountA.copy(absUsername = " ")))
        assertEquals(
            baselineKey(BookSource.LIBRIVOX),
            baselineKey(BookSource.LIBRIVOX, accountA),
        )
    }
}
