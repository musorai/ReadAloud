package org.readaloud.app.ui.screens.series

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.repository.SeriesCrossResolver
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.BrowseSort
import org.readaloud.app.domain.model.EntityBooksPage
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.EntitySearchResults
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.model.SeriesBookEntry
import org.readaloud.app.domain.model.SeriesPartner
import org.readaloud.app.domain.model.TrackedSeries
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.model.WorkState
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SeriesRepository
import org.readaloud.app.domain.repository.SettingsRepository
import java.io.IOException

/**
 * The series page's F8.8 states (M48): the OWN listing shows before the
 * partner resolves, a failed own listing is a retryable error, and a
 * disabled partner source keeps the own listing (F8.5 enablement).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SeriesDetailViewModelTest {

    private class StubEntitySearchRepository : EntitySearchRepository {
        /** Targets whose listing fetch hangs forever (the partner in flight). */
        val hangTargets = mutableSetOf<String>()

        /** Targets whose listing fetch throws (the dead page). */
        val failTargets = mutableSetOf<String>()

        /** Every booksFor target, in order - the enablement-gate probe. */
        val booksForCalls = mutableListOf<EntityRefTarget>()

        val booksBySource = mutableMapOf(
            BookSource.KNIGAVUHE to listOf(
                Book("kv1", BookSource.KNIGAVUHE, "Книга 1", "Сапфир", seriesPosition = "1."),
                Book("kv2", BookSource.KNIGAVUHE, "Книга 2", "Сапфир", seriesPosition = "2."),
            ),
            BookSource.AKNINGA to listOf(
                Book("ak1", BookSource.AKNINGA, "Ак книга", "Сапфир"),
            ),
        )

        override fun supports(source: BookSource): Boolean =
            source == BookSource.KNIGAVUHE || source == BookSource.AKNINGA

        override suspend fun search(query: String, source: BookSource): EntitySearchResults =
            EntitySearchResults()

        override suspend fun booksFor(target: EntityRefTarget): EntityBooksPage {
            booksForCalls.add(target)
            val key = "${target.source.name}:${target.id}"
            if (key in hangTargets) awaitCancellation()
            if (key in failTargets) throw IOException("listing failed")
            return EntityBooksPage(books = booksBySource[target.source].orEmpty())
        }

        override suspend fun genreSuggestions(source: BookSource): List<String> = emptyList()
    }

    private class StubFollowRepository : FollowRepository {
        val follows = MutableStateFlow<List<Follow>>(emptyList())
        override fun observeFollows(): Flow<List<Follow>> = follows
        override fun observeFollows(type: FollowEntityType): Flow<List<Follow>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun isFollowing(type: FollowEntityType, source: BookSource, externalId: String) = false
        override suspend fun follow(type: FollowEntityType, source: BookSource, externalId: String, displayName: String) = Unit
        override suspend fun unfollow(type: FollowEntityType, source: BookSource, externalId: String) = Unit
        override suspend fun setPartner(
            type: FollowEntityType,
            source: BookSource,
            externalId: String,
            partner: SeriesPartner?,
        ) = Unit
    }

    private class StubPlaybackRepository : PlaybackRepository {
        override fun observePosition(bookId: String, source: BookSource): Flow<PlaybackPosition?> =
            kotlinx.coroutines.flow.flowOf(null)
        override suspend fun getPosition(bookId: String, source: BookSource): PlaybackPosition? = null
        override suspend fun savePosition(position: PlaybackPosition) = Unit
        override suspend fun clearPosition(bookId: String, source: BookSource) = Unit
        override suspend fun getMostRecentPosition(): PlaybackPosition? = null
        override fun observeAllPositions(): Flow<List<PlaybackPosition>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override fun observeContinueListening(includeFinished: Boolean): Flow<List<org.readaloud.app.domain.model.ContinueItem>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun removeFromContinue(bookId: String, source: BookSource) = Unit
        override suspend fun restoreFromContinue(bookId: String, source: BookSource) = Unit
        override suspend fun permanentlyDelete(bookId: String, source: BookSource) = Unit
        override fun observeTrashed(): Flow<List<PlaybackPosition>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override fun observeTrashedContinue(): Flow<List<org.readaloud.app.domain.model.ContinueItem>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun getMostRecentActivePosition(): PlaybackPosition? = null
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
        override suspend fun bookEntry(seriesId: String, bookId: String, bookSource: String): SeriesBookEntry? = null
        override fun observeWorkStates(): Flow<List<WorkState>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun getWorkState(workKey: String): WorkState? = null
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
        override suspend fun setAbsUrl(url: String) = Unit
        override suspend fun setAbsLibraryId(id: String) = Unit
        override suspend fun setAbsFolderId(id: String) = Unit
        override suspend fun setAbsWifiOnly(enabled: Boolean) = Unit
        override suspend fun setDownloadDestination(
            destination: org.readaloud.app.domain.model.DownloadDestination,
        ) = Unit
        override suspend fun setRememberDownloadDestination(remember: Boolean) = Unit
        override suspend fun setPreferredLanguages(languages: List<String>) = Unit
        override suspend fun setNarrationPreference(preference: org.readaloud.app.domain.model.NarrationPreference) = Unit
        override suspend fun setSkippedSeriesIds(ids: List<String>) = Unit
        override suspend fun setDismissedRecommendations(keys: List<String>) = Unit
        override suspend fun setEnrichmentEnabled(enabled: Boolean) = Unit
        override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) = Unit
        override suspend fun setShelfHidden(types: List<String>) = Unit
        override suspend fun setShelfOrder(types: List<String>) = Unit
        override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) = Unit
        override suspend fun setMutedUpdateTypes(types: List<String>) = Unit
        override suspend fun setUpdateDigest(digest: UpdateDigest) = Unit
        override suspend fun lastDigestAt(): Long? = null
        override suspend fun setLastDigestAt(epochMs: Long) = Unit
    }

    private val entitySearchRepository = StubEntitySearchRepository()
    private val followRepository = StubFollowRepository()
    private val settingsRepository = StubSettingsRepository()

    private fun followWithPartner(): Follow = Follow(
        id = "SERIES:KNIGAVUHE:khimerolog",
        type = FollowEntityType.SERIES,
        source = BookSource.KNIGAVUHE,
        externalId = "khimerolog",
        displayName = "Химеролог",
        followedAt = 1L,
        partner = SeriesPartner(BookSource.AKNINGA, "Химеролог", "Химеролог", 1L),
    )

    private fun createViewModel(): SeriesDetailViewModel {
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
        return SeriesDetailViewModel(
            entitySearchRepository = entitySearchRepository,
            followRepository = followRepository,
            playbackRepository = StubPlaybackRepository(),
            seriesRepository = StubSeriesRepository(),
            settingsRepository = settingsRepository,
            seriesCrossResolver = resolver,
            savedStateHandle = SavedStateHandle(
                mapOf(
                    "source" to "KNIGAVUHE",
                    "seriesId" to "khimerolog",
                    "seriesName" to "Химеролог",
                ),
            ),
        )
    }

    @Before
    fun setUp() {
        // Unconfined: the init-time load runs eagerly up to its first
        // suspension (a hanging partner fetch is a stable mid-flight state).
        Dispatchers.setMain(UnconfinedTestDispatcher())
        followRepository.follows.value = listOf(followWithPartner())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun ownListingShowsBeforeThePartnerResolves() = runTest {
        // F8.8 (M48): the partner fetch hangs in flight; the page still shows
        // the followed source's listing.
        entitySearchRepository.hangTargets.add("AKNINGA:Химеролог")
        val viewModel = createViewModel()

        val state = viewModel.uiState.value
        assertFalse(state.loading)
        assertFalse(state.loadFailed)
        assertEquals(listOf("kv1", "kv2"), state.rows.map { it.book.id })
    }

    @Test
    fun aFailedOwnListingIsARetryableError() = runTest {
        entitySearchRepository.failTargets.add("KNIGAVUHE:khimerolog")
        val viewModel = createViewModel()
        assertTrue(viewModel.uiState.value.loadFailed)
        assertTrue(viewModel.uiState.value.rows.isEmpty())

        // Retry recovers: the fetch succeeds and the rows land (the partner
        // merges back in too - the load is complete, not partial).
        entitySearchRepository.failTargets.clear()
        viewModel.retry()
        val state = viewModel.uiState.value
        assertFalse(state.loadFailed)
        assertTrue(state.rows.map { it.book.id }.containsAll(listOf("kv1", "kv2")))
        assertEquals(
            setOf(BookSource.KNIGAVUHE, BookSource.AKNINGA),
            state.rows.map { it.book.source }.toSet(),
        )
    }

    @Test
    fun aDisabledPartnerSourceKeepsTheOwnListing() = runTest {
        // F8.5: the persisted partner's source is disabled - the own listing
        // shows and the partner's books never join it. The call-site gate
        // keeps the partner's LISTING from even being requested.
        settingsRepository.state.value = AppSettings(enabledSources = listOf("KNIGAVUHE"))
        val viewModel = createViewModel()
        val state = viewModel.uiState.value
        assertFalse(state.loadFailed)
        assertEquals(listOf("kv1", "kv2"), state.rows.map { it.book.id })
        assertTrue(state.rows.none { it.book.source == BookSource.AKNINGA })
        assertTrue(
            "a disabled partner's listing is never fetched",
            entitySearchRepository.booksForCalls.none { it.source == BookSource.AKNINGA },
        )
    }

    @Test
    fun anEnabledPartnerMergesIntoTheListing() = runTest {
        // K3: with the partner's source enabled, the merge lands after the
        // own listing (provider-grouped: akniga is unlabelled).
        val viewModel = createViewModel()
        val state = viewModel.uiState.value
        assertFalse(state.loading)
        assertEquals(
            setOf(BookSource.KNIGAVUHE, BookSource.AKNINGA),
            state.rows.map { it.book.source }.toSet(),
        )
        assertTrue(state.rows.none { it.book.source == BookSource.AKNINGA && it.book.id != "ak1" })
    }
}
