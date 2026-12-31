// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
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
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.LiveRatingLookup
import org.readaloud.app.data.repository.RatingSnapshotStore
import org.readaloud.app.data.repository.ScriptedLiveRatingLookup
import org.readaloud.app.domain.model.AccessKind
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryItemKey
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults
import org.readaloud.app.domain.model.SourceOutcome
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.domain.model.ListeningFacet
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.domain.model.RANK_DETAIL
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.RatingsPresentation
import org.readaloud.app.domain.model.SourceRatingEntry
import org.readaloud.app.domain.repository.ProviderObservationRepository
import org.readaloud.app.testing.FakeBookDao
import org.readaloud.app.testing.FakeChapterDao
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import org.readaloud.app.testing.MapProviderObservationRepo
import org.readaloud.app.testing.TestSettingsRepository
import org.readaloud.app.testing.StubPlaybackRepository
import org.readaloud.app.testing.testDetailRatingsController
import org.readaloud.app.util.DiscoveryClock

/**
 * The shared book view's local restoration (discovery design section 5):
 * typed-key parsing, verified-work offer ordering (best CTA first), and the
 * external listing route with UNGROUPED unverified candidates.
 */
class DiscoveryBookViewModelTest {
    private val createdViewModels = mutableListOf<DiscoveryBookViewModel>()
    private lateinit var mainDispatcher: kotlinx.coroutines.test.TestDispatcher

    @Before
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        createdViewModels.forEach { it.viewModelScope.cancel() }
        mainDispatcher.scheduler.advanceUntilIdle()
        createdViewModels.clear()
        Dispatchers.resetMain()
    }

    private fun entity(id: String, source: String, workKey: String?) = BookEntity(
        id = id, source = source, title = "Dune", author = "Frank Herbert",
        genre = null, description = null, coverUrl = null, durationMs = null,
        workKey = workKey,
    )

    /** Observation rows are stored as the P2 adapter writes them. */
    private class ScriptedObservationRepo :
        org.readaloud.app.domain.repository.ProviderObservationRepository {
        var payload: String? = null
        override suspend fun put(
            providerId: String, market: String, kind: org.readaloud.app.domain.repository.ObservationKind,
            entityId: String, payloadJson: String, matcherVersion: String?, ttlMs: Long?,
        ) = Unit
        override suspend fun fresh(
            providerId: String, market: String, kind: org.readaloud.app.domain.repository.ObservationKind, entityId: String,
        ) = payload?.let {
            org.readaloud.app.domain.repository.ProviderObservation(
                providerId = providerId, market = market, kind = kind, entityId = entityId,
                payloadJson = it, observedAtEpochMs = 0L, expiresAtEpochMs = Long.MAX_VALUE,
            )
        }
        override suspend fun freshPartition(
            providerId: String, market: String, kind: org.readaloud.app.domain.repository.ObservationKind,
        ) = emptyList<org.readaloud.app.domain.repository.ProviderObservation>()
        override suspend fun purgeExpired(currentMatcherVersion: String) = Unit
    }

    private class ScriptedDiscovery : DiscoveryRepository {
        val queries = mutableListOf<DiscoveryQuery>()
        var sources = listOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE, BookSource.ABS_SERVER)
        var result = DiscoveryResults()

        override suspend fun search(query: DiscoveryQuery): DiscoveryResults {
            queries += query
            return result
        }

        override suspend fun enabledSources(): List<BookSource> = sources
    }

    private fun viewModel(
        routeKey: String,
        books: List<BookEntity>,
        payload: String? = null,
        settings: TestSettingsRepository = TestSettingsRepository(),
        constraints: RecordingConstraints = RecordingConstraints(),
        playback: StubPlaybackRepository = StubPlaybackRepository(),
        discovery: ScriptedDiscovery = ScriptedDiscovery(),
        observationRepository: ProviderObservationRepository? = null,
        profileStore: DiscoveryProfileStore = DiscoveryProfileStore(InMemoryPreferencesDataStore()),
        live: LiveRatingLookup = ScriptedLiveRatingLookup(),
    ): DiscoveryBookViewModel {
        val dao = FakeBookDao()
        books.forEach { runBlocking { dao.insertOrIgnore(it) } }
        val observations = observationRepository ?: ScriptedObservationRepo().apply { this.payload = payload }
        return DiscoveryBookViewModel(
            bookDao = dao,
            chapterDao = FakeChapterDao(),
            playbackRepository = playback,
            discoveryRepository = discovery,
            observations = observations,
            settingsRepository = settings,
            savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("key" to routeKey, "constraints" to constraints.encode())),
            detailRatingsController = testDetailRatingsController(settings, observations, profileStore, live = live),
            profileStore = profileStore,
        ).also(createdViewModels::add)
    }

    private fun runBlocking(block: suspend () -> Unit) = kotlinx.coroutines.runBlocking { block() }

    private fun ratingEntry(
        providerId: String,
        storefront: String,
        listingId: String,
        narrator: String? = "Simon Vance",
        language: String? = "en",
        score: Double = 4.7,
    ) = SourceRatingEntry(
        providerId = providerId,
        storefront = storefront,
        label = providerId,
        rating = AttributedRating(providerId, score, 5.0, 25, RatingScope.RECORDING),
        title = "Dune",
        author = "Frank Herbert",
        language = language,
        source = BookSource.entries.firstOrNull { it.name == providerId },
        narrator = narrator,
        listingId = listingId,
        rankFreshness = RANK_DETAIL,
        observedAtEpochMs = 1_000_000L,
    )

    private fun seedRatings(observations: MapProviderObservationRepo, entries: List<SourceRatingEntry>) {
        runBlocking {
            RatingSnapshotStore(
                observations,
                kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
                DiscoveryClock { 1_000_000L },
            ).save(entries)
        }
    }

    private fun awaitSourceRatings(
        vm: DiscoveryBookViewModel,
        predicate: (RatingsPresentation) -> Boolean = { true },
        advance: () -> Unit,
    ): RatingsPresentation {
        repeat(200) {
            advance()
            vm.state.value.sourceRatings
                ?.takeIf { it.hasAnyPublishedRating && predicate(it) }
                ?.let { return it }
            // Snapshot JSON decoding uses Dispatchers.Default, outside the test scheduler.
            Thread.sleep(5)
        }
        error("Timed out waiting for source ratings")
    }

    @Test
    fun keyParsingRoundTripsAllThreeIdentities() = runTest {
        val vm = viewModel("", emptyList())
        assertEquals(
            DiscoveryItemKey.VerifiedWork("ol", "OL123W"),
            vm.parseKey("work:ol:OL123W"),
        )
        assertEquals(
            DiscoveryItemKey.ConnectedRecording(BookSource.LIBRIVOX, "42"),
            vm.parseKey("rec:LIBRIVOX:42"),
        )
        assertEquals(
            DiscoveryItemKey.ExternalListing(ExternalProviderId.AUDIBLE, "US", "B0001"),
            vm.parseKey("ext:AUDIBLE:US:B0001"),
        )
        assertEquals(null, vm.parseKey("garbage"))
    }

    @Test
    fun verifiedWorkRestoresRecordingsAndSortsBestCtaFirst() = runTest {
        val vm = viewModel(
            "work:ol:OL123W",
            listOf(
                entity("lv1", BookSource.LIBRIVOX.name, "OL123W"),
                entity("yd1", BookSource.YANDEX_BOOKS.name, "OL123W"),
            ),
            settings = TestSettingsRepository(
                AppSettings(enabledSources = listOf(BookSource.LIBRIVOX.name, BookSource.YANDEX_BOOKS.name)),
            ),
        )
        testScheduler.advanceUntilIdle()

        val state = vm.state.value
        assertEquals("Dune", state.title)
        assertEquals(2, state.recordings.size)
        // Full access (LibriVox structural) sorts before the Yandex preview.
        assertTrue("first=${state.offers.firstOrNull()}", state.offers.first().offer.access.kind == AccessKind.FULL)
        assertTrue(state.offers.last().offer.access.kind == AccessKind.PREVIEW)
        assertFalse(state.missing)
    }

    @Test
    fun offersKeepSeparateRecordingIdsForNarratorsOnTheSameProvider() = runTest {
        val vm = viewModel(
            "work:ol:OL123W",
            listOf(
                entity("first", BookSource.LIBRIVOX.name, "OL123W").copy(narrator = "First reader"),
                entity("second", BookSource.LIBRIVOX.name, "OL123W").copy(narrator = "Second reader"),
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(
            mapOf("First reader" to "first", "Second reader" to "second"),
            vm.state.value.offers.associate { it.offer.narrator to it.recording.id },
        )
    }

    @Test
    fun settingsChangesReorderExistingEligibleOffers() = runTest {
        val settings = TestSettingsRepository(
            AppSettings(absUrl = "https://library.example", absUsername = "reader"),
        )
        val vm = viewModel(
            "work:ol:OL123W",
            listOf(
                entity("server", BookSource.ABS_SERVER.name, "OL123W"),
                entity("libri", BookSource.LIBRIVOX.name, "OL123W"),
                entity("archive", BookSource.INTERNET_ARCHIVE.name, "OL123W"),
            ),
            settings = settings,
        )
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("server", "libri", "archive"), vm.state.value.offers.map { it.recording.id })

        settings.moveSourcePriority(ListeningCategory.FREE, null, -1)
        settings.moveSourcePriority(ListeningCategory.FREE, BookSource.INTERNET_ARCHIVE, -1)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("archive", "libri", "server"), vm.state.value.offers.map { it.recording.id })
    }

    @Test
    fun optionsOutsideTheOriginatingLanguageNarrationOrSourceStayVisibleBelowEligibleEditions() = runTest {
        val vm = viewModel(
            "rec:LIBRIVOX:matching",
            listOf(
                entity("matching", BookSource.LIBRIVOX.name, "OL123W").copy(language = "en-US"),
                entity("russian", BookSource.LIBRIVOX.name, "OL123W").copy(language = "ru"),
                entity("synthetic", BookSource.LIBRIVOX.name, "OL123W").copy(
                    language = "en", narrationType = NarrationType.SYNTHETIC.name,
                ),
                entity("other-source", BookSource.INTERNET_ARCHIVE.name, "OL123W").copy(language = "en"),
            ),
            constraints = RecordingConstraints(
                languages = listOf("en"),
                narration = NarrationType.HUMAN,
                sources = listOf(BookSource.LIBRIVOX),
            ),
        )
        testScheduler.advanceUntilIdle()

        val offers = vm.state.value.offers
        assertEquals("matching", offers.first().recording.id)
        assertTrue(offers.first().matchesConstraints)
        assertEquals(setOf("russian", "synthetic", "other-source"), offers.drop(1).map { it.recording.id }.toSet())
        assertTrue(offers.drop(1).none { it.matchesConstraints })
    }

    @Test
    fun progressUpdatesTheResumeOptionWithoutOverridingTheListeningFilter() = runTest {
        val playback = StubPlaybackRepository()
        val vm = viewModel(
            "rec:LIBRIVOX:first",
            listOf(
                entity("first", BookSource.LIBRIVOX.name, "OL123W"),
                entity("other", BookSource.LIBRIVOX.name, "OL123W"),
            ),
            constraints = RecordingConstraints(listening = ListeningFacet.NOT_STARTED),
            playback = playback,
        )
        testScheduler.advanceUntilIdle()
        playback.positions = listOf(PlaybackPosition("first", BookSource.LIBRIVOX, "chapter", 1_000, 1))
        testScheduler.advanceUntilIdle()

        val options = vm.state.value.offers
        assertEquals(listOf("other", "first"), options.map { it.recording.id })
        assertTrue(options.first().matchesConstraints)
        assertFalse(options.last().matchesConstraints)
        assertTrue(options.last().canResume)
    }

    @Test
    fun disabledAlternativeDisappearsFromAnAlreadyOpenBook() = runTest {
        val settings = TestSettingsRepository()
        val vm = viewModel(
            "rec:LIBRIVOX:first",
            listOf(
                entity("first", BookSource.LIBRIVOX.name, "OL123W"),
                entity("archive", BookSource.INTERNET_ARCHIVE.name, "OL123W"),
            ),
            settings = settings,
        )
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("first", "archive"), vm.state.value.offers.map { it.recording.id })

        settings.setSourceEnabled(BookSource.INTERNET_ARCHIVE.name, enabled = false)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("first"), vm.state.value.offers.map { it.recording.id })

        settings.setSourceEnabled(BookSource.INTERNET_ARCHIVE.name, enabled = true)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("first", "archive"), vm.state.value.offers.map { it.recording.id })
    }

    @Test
    fun privateRecordingKeepsListeningOptionsInTheServerLibrary() = runTest {
        val viewModel = viewModel(
            "rec:ABS_SERVER:mine",
            listOf(
                entity("mine", BookSource.ABS_SERVER.name, "OL123W"),
                entity("another-server-copy", BookSource.ABS_SERVER.name, "OL123W"),
                entity("public-recording", BookSource.LIBRIVOX.name, "OL123W"),
            ),
            settings = TestSettingsRepository(
                AppSettings(absUrl = "https://library.example", absUsername = "reader"),
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(
            setOf("mine", "another-server-copy"),
            viewModel.state.value.offers.map { it.recording.id }.toSet(),
        )
    }

    @Test
    fun externalListingRestoresFromTheRetainedObservationWithCandidates() = runTest {
        val payload = """{"title":"Dune","author":"Frank Herbert","detailUrl":"https://www.audible.com/pd/B0001"}"""
        val vm = viewModel(
            "ext:AUDIBLE:US:B0001",
            listOf(entity("lv1", BookSource.LIBRIVOX.name, null)),
            payload = payload,
        )
        testScheduler.advanceUntilIdle()

        val state = vm.state.value
        assertEquals("Dune", state.title)
        assertEquals("https://www.audible.com/pd/B0001", state.externalListing!!.detailUrl)
        // The LibriVox recording matches title+author: a CANDIDATE row,
        // ungrouped and unverified — never presented as the same work.
        assertEquals(listOf("lv1"), state.candidates.map { it.id })
        assertTrue(state.offers.isEmpty())
    }

    @Test
    fun copyLookupKeepsUnverifiedMatchesSeparateAndRetriesOnlyTheFailedProvider() = runTest {
        val verified = entity("verified", BookSource.LIBRIVOX.name, "OL123W").toDomain()
        val unverified = entity("unverified", BookSource.LIBRIVOX.name, null).toDomain()
        val discovery = ScriptedDiscovery().apply {
            sources = listOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE)
            result = DiscoveryResults(
                books = listOf(verified, unverified),
                outcomes = listOf(
                    SourceOutcome(BookSource.LIBRIVOX, SourceStatus.OK),
                    SourceOutcome(BookSource.INTERNET_ARCHIVE, SourceStatus.TIMED_OUT),
                ),
            )
        }
        val vm = viewModel(
            "rec:LIBRIVOX:first",
            listOf(entity("first", BookSource.LIBRIVOX.name, "OL123W")),
            discovery = discovery,
        )
        testScheduler.advanceUntilIdle()
        assertTrue(discovery.queries.isEmpty())
        vm.findCopies()
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("first", "verified"), vm.state.value.offers.map { it.recording.id }.toSet())
        assertEquals(listOf("unverified"), vm.state.value.candidates.map { it.id })

        discovery.result = DiscoveryResults(
            outcomes = listOf(SourceOutcome(BookSource.INTERNET_ARCHIVE, SourceStatus.OK)),
        )
        vm.findCopies(retryFailed = true)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(BookSource.INTERNET_ARCHIVE), discovery.queries.last().sources)
        assertTrue(vm.state.value.lookupFailures.isEmpty())
    }

    @Test
    fun copyLookupFromAConnectedPrivateBookNeverChecksPublicSources() = runTest {
        val discovery = ScriptedDiscovery()
        val vm = viewModel(
            "rec:ABS_SERVER:mine",
            listOf(entity("mine", BookSource.ABS_SERVER.name, "OL123W")),
            settings = TestSettingsRepository(AppSettings(absUrl = "https://library.example")),
            discovery = discovery,
        )
        testScheduler.advanceUntilIdle()

        vm.findCopies()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(BookSource.ABS_SERVER), discovery.queries.single().sources)
        discovery.sources = listOf(BookSource.LIBRIVOX)
        vm.findCopies()
        testScheduler.advanceUntilIdle()
        assertEquals(1, discovery.queries.size)
        assertTrue(vm.state.value.lookupNeedsSources)
    }

    @Test
    fun retainedExternalRatingBuildsNativeSourcePresentation() = runTest {
        val payload = """{"title":"Dune","author":"Frank Herbert","detailUrl":"https://www.audible.com/pd/B0001","ratingScore":4.7,"ratingScale":5.0,"ratingVotes":25,"narrator":"Simon Vance"}"""
        val vm = viewModel("ext:AUDIBLE:US:B0001", emptyList(), payload = payload)
        val presentation = awaitSourceRatings(vm) { testScheduler.advanceUntilIdle() }

        assertTrue(presentation.hasAnyPublishedRating)
        assertEquals(4.7, presentation.recording?.rows?.single()?.rating?.score ?: 0.0, 0.0)
        assertEquals("AUDIBLE", presentation.recording?.rows?.single()?.providerId)
    }

    @Test
    fun disablingLitresRemovesItsSnapshotFromAnOpenBook() = runTest {
        val settings = TestSettingsRepository(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        val observations = MapProviderObservationRepo()
        seedRatings(
            observations,
            listOf(ratingEntry("LITRES", "RU", "123", narrator = "Reader", language = "ru")),
        )
        val vm = viewModel(
            "rec:LITRES:123",
            listOf(entity("123", BookSource.LITRES.name, null).copy(language = "ru", narrator = "Reader")),
            settings = settings,
            observationRepository = observations,
        )
        val initial = awaitSourceRatings(vm) { testScheduler.advanceUntilIdle() }
        assertEquals(listOf("LITRES"), initial.recording?.rows?.map { it.providerId })

        settings.setSourceEnabled(BookSource.LITRES.name, false)
        testScheduler.advanceUntilIdle()

        assertTrue(vm.state.value.sourceRatings?.recording?.rows.orEmpty().none { it.providerId == "LITRES" })
    }

    @Test
    fun disablingChartsRemovesAudibleSnapshotFromAnOpenBook() = runTest {
        val observations = MapProviderObservationRepo()
        val profileStore = DiscoveryProfileStore(InMemoryPreferencesDataStore())
        seedRatings(observations, listOf(ratingEntry("AUDIBLE", "US", "B0TEST0001")))
        val vm = viewModel(
            "rec:LIBRIVOX:local",
            listOf(
                entity("local", BookSource.LIBRIVOX.name, null).copy(
                    language = "en",
                    narrator = "Simon Vance",
                ),
            ),
            observationRepository = observations,
            profileStore = profileStore,
        )
        val initial = awaitSourceRatings(vm) { testScheduler.advanceUntilIdle() }
        assertEquals(listOf("AUDIBLE"), initial.recording?.rows?.map { it.providerId })

        profileStore.setChartsEnabled(false)
        testScheduler.advanceUntilIdle()

        assertTrue(vm.state.value.sourceRatings?.recording?.rows.orEmpty().none { it.providerId == "AUDIBLE" })
    }

    @Test
    fun ratingMeasureMapsToSourcePublicListLabel() {
        val vm = viewModel("ext:APPLE_BOOKS:US:1", emptyList())
        assertEquals(
            org.readaloud.app.R.string.source_public_list,
            vm.measureLabelOf(org.readaloud.app.domain.model.PopularRanking.Measure.RATING.name),
        )
    }

    @Test
    fun missingObservationIsARetryableMiss() = runTest {
        val vm = viewModel("ext:APPLE_BOOKS:US:404", emptyList())
        testScheduler.advanceUntilIdle()
        assertTrue(vm.state.value.missing)
        vm.reload()
        testScheduler.advanceUntilIdle()
        assertTrue(vm.state.value.missing)
    }

    @Test
    fun liveRefreshReplacesTheLocalProviderRowWithoutDuplication() = runTest {
        val live = ScriptedLiveRatingLookup().apply {
            audibleResult = listOf(
                ratingEntry("AUDIBLE", "US", "B0LIVE0001", score = 4.87),
            )
        }
        val payload = """{"title":"Dune","author":"Frank Herbert","detailUrl":"https://www.audible.com/pd/B0LIVE0001","ratingScore":4.1,"ratingScale":5.0,"ratingVotes":100,"narrator":"Simon Vance"}"""
        val vm = viewModel(
            "ext:AUDIBLE:US:B0LIVE0001",
            emptyList(),
            payload = payload,
            live = live,
        )

        val presentation = awaitSourceRatings(
            vm,
            predicate = { candidate ->
                candidate.recording?.rows?.any {
                    it.providerId == "AUDIBLE" && it.rating.score == 4.87
                } == true
            },
            advance = { testScheduler.advanceUntilIdle() },
        )

        assertEquals(
            1,
            presentation.recording?.rows.orEmpty().count {
                it.providerId == "AUDIBLE" && it.storefront == "US"
            },
        )
        assertTrue(live.audibleCalls.isNotEmpty())
        assertTrue(live.audibleCalls.all { it.first in setOf("US", "GB") })
    }

    @Test
    fun disablingLitresDuringLiveFetchRejectsTheStaleGeneration() = runTest {
        val settings = TestSettingsRepository(AppSettings(enabledSources = listOf(BookSource.LITRES.name)))
        val observations = MapProviderObservationRepo()
        seedRatings(
            observations,
            listOf(ratingEntry("LITRES", "RU", "123", narrator = "Reader", language = "ru")),
        )
        val live = ScriptedLiveRatingLookup().apply {
            litresGate = CompletableDeferred()
            litresStarted = CompletableDeferred()
            litresResult = ratingEntry(
                "LITRES",
                "RU",
                "123",
                narrator = "Reader",
                language = "ru",
                score = 4.95,
            )
        }
        val vm = viewModel(
            "rec:LITRES:123",
            listOf(entity("123", BookSource.LITRES.name, null).copy(language = "ru", narrator = "Reader")),
            settings = settings,
            observationRepository = observations,
            live = live,
        )
        awaitSourceRatings(vm, advance = { testScheduler.advanceUntilIdle() })
        var waits = 0
        while (live.litresStarted?.isCompleted != true && waits < 200) {
            testScheduler.advanceUntilIdle()
            Thread.sleep(5)
            waits++
        }
        testScheduler.advanceUntilIdle()
        assertTrue(live.litresStarted?.isCompleted == true)

        settings.setSourceEnabled(BookSource.LITRES.name, false)
        testScheduler.advanceUntilIdle()
        assertTrue(vm.state.value.sourceRatings?.recording?.rows.orEmpty().none { it.providerId == "LITRES" })

        live.litresGate?.complete(Unit)
        repeat(100) {
            testScheduler.advanceUntilIdle()
            Thread.sleep(2)
        }

        assertTrue(vm.state.value.sourceRatings?.recording?.rows.orEmpty().none { it.providerId == "LITRES" })
    }
}
