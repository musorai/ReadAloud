// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.series

import androidx.lifecycle.SavedStateHandle
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.readaloud.app.data.remote.akniga.AknigaCrypto
import org.readaloud.app.data.remote.akniga.AknigaHttpClient
import org.readaloud.app.data.remote.akniga.AknigaScraper
import org.readaloud.app.data.remote.knigavuhe.KnigavuheHttpClient
import org.readaloud.app.data.remote.knigavuhe.KnigavuheScraper
import org.readaloud.app.data.repository.SeriesCrossResolver
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityBooksPage
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.EntitySearchResults
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.SeriesPartner
import org.readaloud.app.domain.model.WorkState
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SeriesRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.testing.TestSettingsRepository

/**
 * The series page's ViewModel, JVM-tested (F8.8 M48 + F8.5 review round):
 * the own listing shows before the partner resolves and the merge lands
 * after it; a failed own listing is a retryable error; a disabled partner's
 * source never even fetches; the INCOMPLETE note combines the own page's
 * verdict with the partner page's (review round 6, item 2).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SeriesDetailViewModelTest {

    private class StubEntitySearchRepository : EntitySearchRepository {
        /** KNIGAVUHE = the own listing; AKNINGA = the partner listing. */
        var ownPage = EntityBooksPage(
            books = listOf(
                Book(id = "own-1", source = BookSource.KNIGAVUHE, title = "Own", author = "A"),
            ),
            incomplete = false,
        )
        var partnerPage = EntityBooksPage(
            books = listOf(
                Book(id = "partner-1", source = BookSource.AKNINGA, title = "Partner", author = "A"),
            ),
            incomplete = false,
        )

        /** Targets whose listing fetch hangs forever (the partner in flight). */
        val hangTargets = mutableSetOf<String>()

        /** Targets whose listing fetch throws (the dead page). */
        val failTargets = mutableSetOf<String>()

        /** Every booksFor target, in order - the enablement-gate probe. */
        val booksForCalls = mutableListOf<EntityRefTarget>()

        override fun supports(source: BookSource): Boolean =
            source == BookSource.KNIGAVUHE || source == BookSource.AKNINGA

        override suspend fun search(query: String, source: BookSource): EntitySearchResults =
            EntitySearchResults()

        override suspend fun booksFor(target: EntityRefTarget): EntityBooksPage {
            booksForCalls.add(target)
            val key = "${target.source.name}:${target.id}"
            if (key in hangTargets) awaitCancellation()
            if (key in failTargets) throw IOException("listing failed")
            return if (target.source == BookSource.AKNINGA) partnerPage else ownPage
        }

        override suspend fun genreSuggestions(source: BookSource): List<String> = emptyList()
    }

    private class StubFollowRepository : FollowRepository {
        val follows = MutableStateFlow<List<Follow>>(emptyList())
        override fun observeFollows(): Flow<List<Follow>> = follows
        override fun observeFollows(type: FollowEntityType): Flow<List<Follow>> = follows
        override suspend fun isFollowing(type: FollowEntityType, source: BookSource, externalId: String) = false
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
        ) = Unit
    }

    private class StubPlaybackRepository : PlaybackRepository {
        override fun observePosition(bookId: String, source: BookSource): Flow<org.readaloud.app.domain.model.PlaybackPosition?> =
            flowOf(null)
        override suspend fun getPosition(bookId: String, source: BookSource) = null
        override suspend fun savePosition(position: org.readaloud.app.domain.model.PlaybackPosition) = Unit
        override suspend fun clearPosition(bookId: String, source: BookSource) = Unit
        override suspend fun getMostRecentPosition(): org.readaloud.app.domain.model.PlaybackPosition? = null
        override fun observeAllPositions(): Flow<List<org.readaloud.app.domain.model.PlaybackPosition>> =
            flowOf(emptyList())
        override fun observeContinueListening(includeFinished: Boolean): Flow<List<org.readaloud.app.domain.model.ContinueItem>> =
            flowOf(emptyList())
        override suspend fun removeFromContinue(bookId: String, source: BookSource) = Unit
        override suspend fun restoreFromContinue(bookId: String, source: BookSource) = Unit
        override suspend fun permanentlyDelete(bookId: String, source: BookSource) = Unit
        override fun observeTrashed(): Flow<List<org.readaloud.app.domain.model.PlaybackPosition>> =
            flowOf(emptyList())
        override fun observeTrashedContinue(): Flow<List<org.readaloud.app.domain.model.ContinueItem>> =
            flowOf(emptyList())
        override suspend fun getMostRecentActivePosition(): org.readaloud.app.domain.model.PlaybackPosition? = null
        override suspend fun touchLastPlayed(bookId: String, source: org.readaloud.app.domain.model.BookSource) = Unit
    }

    private class StubSeriesRepository : SeriesRepository {
        val workStates = MutableStateFlow<List<WorkState>>(emptyList())
        override fun observeSeries(): Flow<List<org.readaloud.app.domain.model.TrackedSeries>> =
            flowOf(emptyList())
        override suspend fun get(id: String) = null
        override suspend fun upsertSeries(series: org.readaloud.app.domain.model.TrackedSeries) = Unit
        override suspend fun deleteSeries(id: String) = Unit
        override fun observeBooks(seriesId: String): Flow<List<org.readaloud.app.domain.model.SeriesBookEntry>> =
            flowOf(emptyList())
        override suspend fun replaceBooks(seriesId: String, entries: List<org.readaloud.app.domain.model.SeriesBookEntry>) =
            Unit
        override suspend fun upsertBook(entry: org.readaloud.app.domain.model.SeriesBookEntry) = Unit
        override suspend fun bookEntry(seriesId: String, bookId: String, bookSource: String) = null
        override fun observeWorkStates(): Flow<List<WorkState>> = workStates
        override suspend fun getWorkState(workKey: String) = null
        override suspend fun clearWorkRead(workKey: String) = Unit
        override suspend fun setWorkRead(workKey: String, read: Boolean) = Unit
    }

    private val entitySearchRepository = StubEntitySearchRepository()
    private val followRepository = StubFollowRepository()
    private val seriesRepository = StubSeriesRepository()
    private val settingsRepository = TestSettingsRepository(AppSettings(enabledSources = listOf("KNIGAVUHE", "AKNINGA")))

    @Before
    fun setUp() {
        // Unconfined: the init-time load runs eagerly up to its first
        // suspension (a hanging partner fetch is a stable mid-flight state).
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun followedWithPartner() {
        followRepository.follows.value = listOf(
            Follow(
                id = "f1",
                type = FollowEntityType.SERIES,
                source = BookSource.KNIGAVUHE,
                externalId = "ploskijj-mir",
                displayName = "Плоский мир",
                followedAt = 0,
                partner = SeriesPartner(
                    source = BookSource.AKNINGA,
                    externalId = "himerolog",
                    name = "Химеролог",
                    resolvedAt = 0,
                ),
            ),
        )
    }

    private fun createViewModel(): SeriesDetailViewModel {
        val json = Json { ignoreUnknownKeys = true }
        val resolver = SeriesCrossResolver(
            KnigavuheScraper(KnigavuheHttpClient(okhttp3.OkHttpClient()), json),
            AknigaScraper(AknigaHttpClient(AknigaCrypto(), json, okhttp3.OkHttpClient()), json),
            followRepository,
            settingsRepository,
        )
        return SeriesDetailViewModel(
            entitySearchRepository = entitySearchRepository,
            followRepository = followRepository,
            playbackRepository = StubPlaybackRepository(),
            seriesRepository = seriesRepository,
            settingsRepository = settingsRepository,
            seriesCrossResolver = resolver,
            savedStateHandle = SavedStateHandle(
                mapOf(
                    "source" to "KNIGAVUHE",
                    "seriesId" to "ploskijj-mir",
                    "seriesName" to "Плоский мир",
                ),
            ),
        )
    }

    // --- F8.8 (M48): own listing first, retryable error, partner gates ---

    @Test
    fun ownListingShowsBeforeThePartnerResolves() {
        // The partner fetch hangs in flight; the page still shows the
        // followed source's listing.
        entitySearchRepository.hangTargets.add("AKNINGA:himerolog")
        val viewModel = createViewModel()
        followedWithPartner()

        val state = viewModel.uiState.value
        assertFalse(state.loading)
        assertFalse(state.loadFailed)
        assertEquals(listOf("own-1"), state.rows.map { it.book.id })
    }

    @Test
    fun anEnabledPartnerMergesIntoTheListing() {
        followedWithPartner()
        val viewModel = createViewModel()
        val state = viewModel.uiState.value
        assertFalse(state.loading)
        assertEquals(
            setOf(BookSource.KNIGAVUHE, BookSource.AKNINGA),
            state.rows.map { it.book.source }.toSet(),
        )
    }

    @Test
    fun aFailedOwnListingIsARetryableError() {
        entitySearchRepository.failTargets.add("KNIGAVUHE:ploskijj-mir")
        val viewModel = createViewModel()
        assertTrue(viewModel.uiState.value.loadFailed)
        assertTrue(viewModel.uiState.value.rows.isEmpty())

        // Retry recovers: the fetch succeeds and the rows land (the partner
        // merge completes the load).
        entitySearchRepository.failTargets.clear()
        viewModel.retry()
        val state = viewModel.uiState.value
        assertFalse(state.loadFailed)
        assertTrue(state.rows.map { it.book.id }.containsAll(listOf("own-1")))
    }

    @Test
    fun aDisabledPartnerSourceKeepsTheOwnListing() {
        // F8.5: the persisted partner's source is disabled - the own listing
        // shows and the partner's listing is never even requested.
        settingsRepository.state.value = AppSettings(enabledSources = listOf("KNIGAVUHE"))
        followedWithPartner()
        val viewModel = createViewModel()
        val state = viewModel.uiState.value
        assertFalse(state.loadFailed)
        assertEquals(listOf("own-1"), state.rows.map { it.book.id })
        assertTrue(state.rows.none { it.book.source == BookSource.AKNINGA })
        assertTrue(
            "a disabled partner's listing is never fetched",
            entitySearchRepository.booksForCalls.none { it.source == BookSource.AKNINGA },
        )
    }

    // --- F6 review round 6, item 2: the incomplete note combines both pages ---

    @Test
    fun aCompleteOwnPageWithAnIncompletePartnerShowsTheNote() {
        entitySearchRepository.ownPage = entitySearchRepository.ownPage.copy(incomplete = false)
        entitySearchRepository.partnerPage = entitySearchRepository.partnerPage.copy(incomplete = true)
        followedWithPartner()
        val viewModel = createViewModel()
        assertTrue("the partner's incompleteness shows", viewModel.uiState.value.incomplete)
        assertEquals(
            listOf("own-1", "partner-1"),
            viewModel.uiState.value.rows.map { it.book.id },
        )
    }

    @Test
    fun twoCompletePagesShowNoNote() {
        entitySearchRepository.ownPage = entitySearchRepository.ownPage.copy(incomplete = false)
        entitySearchRepository.partnerPage = entitySearchRepository.partnerPage.copy(incomplete = false)
        followedWithPartner()
        val viewModel = createViewModel()
        assertFalse(viewModel.uiState.value.incomplete)
    }

    @Test
    fun anIncompleteOwnPageShowsTheNoteWithoutAPartner() {
        entitySearchRepository.ownPage = entitySearchRepository.ownPage.copy(incomplete = true)
        val viewModel = createViewModel()
        assertTrue(viewModel.uiState.value.incomplete)
    }

    @Test
    fun nextActionFillsAnUnreadVolumeBeforeACompletedLaterBook() {
        entitySearchRepository.ownPage = EntityBooksPage(
            books = (1..3).map { volume ->
                Book(
                    id = "volume-$volume",
                    source = BookSource.KNIGAVUHE,
                    title = "Volume $volume",
                    author = "A",
                    seriesPosition = volume.toString(),
                    workKey = "work-$volume",
                )
            },
            incomplete = false,
        )
        seriesRepository.workStates.value = listOf(WorkState("work-1", true, 1), WorkState("work-3", true, 1))
        val result = createViewModel().uiState.value
        assertEquals("volume-2", result.nextBook?.id)
        assertTrue(result.nextBookFillsGap)
    }
}
