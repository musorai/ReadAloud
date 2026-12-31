// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.shelflist

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.DownloadDestination
import org.readaloud.app.domain.model.NarrationPreference
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * JVM ViewModel tests for the F7.1 stale-result guard on the shelf list:
 * every load belongs to a generation; a newer request supersedes (cancels)
 * the older one, and an older result that still completes never writes -
 * not a books merge, not a flag.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ShelfListViewModelTest {

    private class StubSettingsRepository : SettingsRepository {
        val state = MutableStateFlow(org.readaloud.app.domain.model.AppSettings())
        override val settings: Flow<org.readaloud.app.domain.model.AppSettings> = state
        override suspend fun setEnabledSources(sources: List<String>) {
            state.update { it.copy(enabledSources = sources) }
        }

        override suspend fun setSourceEnabled(sourceName: String, enabled: Boolean) = error("unused")
        override suspend fun addSkippedSeriesId(id: String) = error("unused")
        override suspend fun removeSkippedSeriesId(id: String) = error("unused")
        override suspend fun addPreferredLanguage(tag: String) = error("unused")
        override suspend fun removePreferredLanguage(tag: String) = error("unused")
        override suspend fun clearPreferredLanguages() = error("unused")
        override suspend fun setShelfHidden(typeName: String, visible: Boolean) = error("unused")
        override suspend fun clearHiddenShelves() = error("unused")
        override suspend fun restoreShelfDefaults() = error("unused")
        override suspend fun moveSourcePriority(category: ListeningCategory, source: BookSource?, by: Int) = error("unused")

        override suspend fun moveShelf(typeName: String, up: Boolean) = error("unused")
        override suspend fun setUpdateTypeMuted(typeName: String, muted: Boolean) = error("unused")
        override suspend fun setBrowseSort(sort: BrowseSort) = error("unused")
        override suspend fun setPlaybackSpeed(speed: Float) = error("unused")
        override suspend fun setSkipIntervalSeconds(seconds: Int) = error("unused")
        override suspend fun setCacheLimitBytes(bytes: Long) = error("unused")
        override suspend fun setAutoCleanup(enabled: Boolean) = error("unused")
        override suspend fun setAbsLibraryId(id: String) = error("unused")
        override suspend fun setAbsFolderId(id: String) = error("unused")
        override suspend fun setAbsLibrarySelection(libraryId: String, folderId: String) = error("unused")
        override suspend fun clearAbsConnection() = error("unused")
        override suspend fun setAbsWifiOnly(enabled: Boolean) = error("unused")
        override suspend fun setDownloadDestination(destination: DownloadDestination) = error("unused")
        override suspend fun setRememberDownloadDestination(remember: Boolean) = error("unused")
        override suspend fun setPreferredLanguages(languages: List<String>) = error("unused")
        override suspend fun setSkippedSeriesIds(ids: List<String>) = error("unused")
        override suspend fun addDismissedRecommendation(key: String) = error("unused")
        override suspend fun removeDismissedRecommendation(key: String) = error("unused")
        override suspend fun setEnrichmentEnabled(enabled: Boolean) = error("unused")
        override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) = error("unused")
        override suspend fun setShelfOrder(types: List<String>) = error("unused")
        override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) = error("unused")
        override suspend fun setMutedUpdateTypes(types: List<String>) = error("unused")
        override suspend fun setUpdateDigest(digest: UpdateDigest) = error("unused")
        override suspend fun setNarrationPreference(preference: NarrationPreference) = error("unused")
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
        override suspend fun lastDigestAt(): Long? = error("unused")
        override suspend fun setLastDigestAt(epochMs: Long) = error("unused")
    }

    /**
     * The fake with delays (F7.1): a queued gate parks the next search, so a
     * superseded load can complete at any later point in the test.
     */
    private class StubDiscoveryRepository : DiscoveryRepository {
        val searchCalls = mutableListOf<DiscoveryQuery>()

        /** Parks the next search() on this gate instead of returning. */
        val gates = ArrayDeque<CompletableDeferred<DiscoveryResults>>()

        /** The result a non-parked search returns when [queuedResults] is empty. */
        var nextResult = DiscoveryResults()
        val queuedResults = ArrayDeque<DiscoveryResults>()

        override suspend fun search(query: DiscoveryQuery): DiscoveryResults {
            searchCalls.add(query)
            val gate = gates.removeFirstOrNull()
            if (gate != null) return gate.await()
            return queuedResults.removeFirstOrNull() ?: nextResult
        }

        override suspend fun enabledSources(): List<BookSource> = listOf(BookSource.LIBRIVOX)
    }

    private val settingsRepository = StubSettingsRepository()
    private val discoveryRepository = StubDiscoveryRepository()

    private lateinit var viewModel: ShelfListViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): ShelfListViewModel = ShelfListViewModel(
        discoveryRepository = discoveryRepository,
        settingsRepository = settingsRepository,
    )

    private fun book(id: String) = Book(id = id, source = BookSource.LIBRIVOX, title = "Book $id", author = "A")

    /**
     * The init page-0 load parks; a Retry supersedes it and lands first; the
     * stale page-0 result completing afterwards writes nothing.
     */
    @Test
    fun supersededPageZeroResultNeverLands() = runTest {
        val initialLoad = CompletableDeferred<DiscoveryResults>()
        discoveryRepository.gates.addLast(initialLoad) // parks the init load
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.loading)
        assertTrue(viewModel.uiState.value.books.isEmpty())

        // Retry supersedes the parked load and parks in turn.
        val retryLoad = CompletableDeferred<DiscoveryResults>()
        discoveryRepository.gates.addLast(retryLoad)
        viewModel.retry()
        testScheduler.advanceUntilIdle()

        // The fresh (retry) result lands first.
        retryLoad.complete(
            DiscoveryResults(books = listOf(book("fresh")), hasMore = false),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("fresh"), viewModel.uiState.value.books.map { it.id })
        assertFalse(viewModel.uiState.value.loading)

        // The stale page-0 result completes afterwards: nothing lands.
        initialLoad.complete(
            DiscoveryResults(books = listOf(book("stale")), hasMore = false),
        )
        testScheduler.advanceUntilIdle()
        assertEquals("the stale result never overwrites the retry", listOf("fresh"), viewModel.uiState.value.books.map { it.id })
        assertFalse(viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.loading)
    }

    /**
     * An append superseded by a Retry is dropped wholesale: the retry's
     * page-0 result replaces the list (no merge with the superseded append),
     * and the append's loading flag does not survive.
     */
    @Test
    fun appendSupersededByRetryDoesNotMerge() = runTest {
        discoveryRepository.nextResult = DiscoveryResults(
            books = listOf(book("b1")),
            hasMore = true,
        )
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("b1"), viewModel.uiState.value.books.map { it.id })
        assertTrue(viewModel.uiState.value.canLoadMore)

        // The append parks mid-flight.
        discoveryRepository.gates.addLast(CompletableDeferred())
        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isLoadingMore)

        // Retry supersedes the append and lands a plain page-0 result.
        viewModel.retry()
        discoveryRepository.nextResult = DiscoveryResults(
            books = listOf(book("fresh")),
            hasMore = false,
        )
        testScheduler.advanceUntilIdle()
        assertEquals(
            "the retry's page-0 result replaces the list, the parked append never merges",
            listOf("fresh"),
            viewModel.uiState.value.books.map { it.id },
        )
        assertFalse(viewModel.uiState.value.isLoadingMore)
        assertFalse(viewModel.uiState.value.canLoadMore)
        assertFalse(viewModel.uiState.value.loading)
        assertFalse(viewModel.uiState.value.error)
    }

    @Test
    fun appendPassesSourceCursorsAndFreshLoadResetsThem() = runTest {
        discoveryRepository.queuedResults.add(
            DiscoveryResults(
                books = listOf(book("b1")), hasMore = true,
                continuations = mapOf(BookSource.LIBRIVOX to "3"),
            ),
        )
        discoveryRepository.queuedResults.add(
            DiscoveryResults(
                books = listOf(book("b2")), hasMore = false,
                continuations = mapOf(BookSource.LIBRIVOX to ""),
            ),
        )
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        assertTrue(discoveryRepository.searchCalls.first().cursors.isEmpty())
        assertFalse(discoveryRepository.searchCalls.first().includeEntities)

        viewModel.loadMore()
        testScheduler.advanceUntilIdle()
        assertEquals(mapOf(BookSource.LIBRIVOX to "3"), discoveryRepository.searchCalls[1].cursors)
        assertFalse(discoveryRepository.searchCalls[1].includeEntities)
        assertEquals(listOf("b1", "b2"), viewModel.uiState.value.books.map { it.id })

        viewModel.retry()
        testScheduler.advanceUntilIdle()
        assertEquals(0, discoveryRepository.searchCalls.last().page)
        assertTrue(discoveryRepository.searchCalls.last().cursors.isEmpty())
    }

    @Test
    fun zeroEnabledSourcesFinishLoadingWithoutQuerying() = runTest {
        settingsRepository.state.value = org.readaloud.app.domain.model.AppSettings(
            enabledSources = emptyList(),
            discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT,
        )
        viewModel = createViewModel()
        testScheduler.advanceUntilIdle()
        assertFalse(viewModel.uiState.value.loading)
        assertTrue(viewModel.uiState.value.books.isEmpty())
        assertFalse(viewModel.uiState.value.canLoadMore)
        assertTrue(discoveryRepository.searchCalls.isEmpty())
    }
}
