package org.readaloud.app.ui.screens.series

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EntityBooksPage
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRefTarget
import org.readaloud.app.domain.model.EntitySearchResults
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.SeriesPartner
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.EntitySearchRepository
import org.readaloud.app.domain.repository.FollowRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SeriesRepository

/**
 * Review round 6, item 2: the series page's INCOMPLETE note combines the own
 * page's verdict with the PARTNER page's - a complete own listing merged
 * with an incomplete partner page still says "incomplete".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SeriesDetailViewModelTest {

    private class StubEntitySearchRepository : EntitySearchRepository {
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

        override fun supports(source: BookSource): Boolean = true
        override suspend fun search(query: String, source: BookSource): EntitySearchResults =
            EntitySearchResults()

        override suspend fun booksFor(target: EntityRefTarget): EntityBooksPage =
            if (target.source == BookSource.AKNINGA) partnerPage else ownPage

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
            partner: org.readaloud.app.domain.model.SeriesPartner?,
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
    }

    private class StubSeriesRepository : SeriesRepository {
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
        override fun observeWorkStates(): Flow<List<org.readaloud.app.domain.model.WorkState>> =
            flowOf(emptyList())
        override suspend fun getWorkState(workKey: String) = null
        override suspend fun setWorkRead(workKey: String, read: Boolean) = Unit
    }

    private class StubBookRepository : BookRepository {
        override suspend fun search(query: org.readaloud.app.domain.model.SearchQuery) =
            org.readaloud.app.domain.model.SourcePage(books = emptyList())
        override suspend fun getBookDetails(bookId: String, source: BookSource) = error("unused")
        override suspend fun getNewReleases(
            source: BookSource,
            page: Int,
            languageOverride: List<String>?,
        ) = org.readaloud.app.domain.model.SourcePage(books = emptyList())
        override fun getBookmarks(): Flow<List<Book>> = flowOf(emptyList())
        override suspend fun setBookmarked(book: Book, isBookmarked: Boolean) = Unit
        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? = null
        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? = null
    }

    private val entitySearchRepository = StubEntitySearchRepository()
    private val followRepository = StubFollowRepository()

    private lateinit var viewModel: SeriesDetailViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): SeriesDetailViewModel {
        val json = Json { ignoreUnknownKeys = true }
        val resolver = SeriesCrossResolver(
            KnigavuheScraper(KnigavuheHttpClient(okhttp3.OkHttpClient()), json),
            AknigaScraper(AknigaHttpClient(AknigaCrypto(), json, okhttp3.OkHttpClient()), json),
            followRepository,
            // Real settings repo over a no-op DataStore is overkill: the
            // resolver returns the persisted partner before touching settings.
            object : org.readaloud.app.domain.repository.SettingsRepository {
                override val settings: Flow<org.readaloud.app.domain.model.AppSettings> =
                    flowOf(org.readaloud.app.domain.model.AppSettings())
                override suspend fun setEnabledSources(sources: List<String>) = Unit
                override suspend fun setBrowseSort(sort: org.readaloud.app.domain.model.BrowseSort) = Unit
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
                override suspend fun setSkippedSeriesIds(ids: List<String>) = Unit
                override suspend fun setDismissedRecommendations(keys: List<String>) = Unit
                override suspend fun setEnrichmentEnabled(enabled: Boolean) = Unit
                override suspend fun setExpansionDisclosureAccepted(accepted: Boolean) = Unit
                override suspend fun setShelfHidden(types: List<String>) = Unit
                override suspend fun setShelfOrder(types: List<String>) = Unit
                override suspend fun setUpdateNotificationsEnabled(enabled: Boolean) = Unit
                override suspend fun setMutedUpdateTypes(types: List<String>) = Unit
                override suspend fun setUpdateDigest(digest: org.readaloud.app.domain.model.UpdateDigest) = Unit
                override suspend fun setNarrationPreference(
                    preference: org.readaloud.app.domain.model.NarrationPreference,
                ) = Unit
            },
        )
        viewModel = SeriesDetailViewModel(
            entitySearchRepository = entitySearchRepository,
            followRepository = followRepository,
            playbackRepository = StubPlaybackRepository(),
            seriesRepository = StubSeriesRepository(),
            seriesCrossResolver = resolver,
            savedStateHandle = SavedStateHandle(
                mapOf(
                    "source" to "KNIGAVUHE",
                    "seriesId" to "ploskijj-mir",
                    "seriesName" to "Плоский мир",
                ),
            ),
        )
        return viewModel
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

    @Test
    fun `a complete own page with an incomplete partner shows the note`() {
        val vm = createViewModel()
        entitySearchRepository.ownPage = entitySearchRepository.ownPage.copy(incomplete = false)
        entitySearchRepository.partnerPage = entitySearchRepository.partnerPage.copy(incomplete = true)
        followedWithPartner()
        test {
            vm.uiState.value.let { state ->
                assertTrue("the partner's incompleteness shows", state.incomplete)
                assertEquals(
                    listOf("own-1", "partner-1"),
                    state.rows.map { it.book.id },
                )
            }
        }
    }

    @Test
    fun `two complete pages show no note`() {
        val vm = createViewModel()
        entitySearchRepository.ownPage = entitySearchRepository.ownPage.copy(incomplete = false)
        entitySearchRepository.partnerPage = entitySearchRepository.partnerPage.copy(incomplete = false)
        followedWithPartner()
        test {
            assertFalse(vm.uiState.value.incomplete)
        }
    }

    @Test
    fun `an incomplete own page shows the note without a partner`() {
        val vm = createViewModel()
        entitySearchRepository.ownPage = entitySearchRepository.ownPage.copy(incomplete = true)
        test {
            assertTrue(vm.uiState.value.incomplete)
        }
    }

    /** Advances the Main test dispatcher until the VM's loader settles. */
    private fun test(block: () -> Unit) {
        kotlinx.coroutines.test.runTest {
            testScheduler.advanceUntilIdle()
            block()
        }
    }
}
