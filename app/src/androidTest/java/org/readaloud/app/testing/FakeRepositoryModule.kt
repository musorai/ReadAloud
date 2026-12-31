// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import dagger.Provides
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.repository.RoomFollowCoverSource
import org.readaloud.app.di.RepositoryModule
import org.readaloud.app.di.SettingsModule
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.FollowCoverSource
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.domain.repository.StoredUpdateCountSource

/**
 * Replaces the real repository and settings modules with in-memory fakes for
 * E2E tests. Installed via @TestInstallIn; real modules stay untouched.
 *
 * The database and the updates DataStore are replaced separately by
 * [FakePersistenceModule]; every instance a test shares with code that
 * outlives a single test is pinned on [FakeHolder].
 */
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [RepositoryModule::class, SettingsModule::class],
)
@Module
object FakeRepositoryModule {

    @Provides
    @Singleton
    fun provideBookRepository(): BookRepository = FakeHolder.bookRepository

    /**
     * The F1.3 cache runs REAL over the pinned in-memory database, like the
     * series repository below: details writes and read-backs hit the same
     * memory tables every test asserts against.
     */
    @Provides
    @Singleton
    fun provideBookCache(
        database: org.readaloud.app.data.local.db.ReadAloudDatabase,
    ): org.readaloud.app.data.local.BookCache =
        org.readaloud.app.data.local.RoomBookCache(
            database,
            database.bookDao(),
            database.chapterDao(),
        )

    /**
     * The unified catalogue runs REAL in E2E tests over the fake graph: the
     * fake book repository's per-source maps (resetFederation) drive merge,
     * partial-failure and scope scenarios without a delegate slot.
     */
    @Provides
    @Singleton
    fun provideDiscoveryRepository(): org.readaloud.app.domain.repository.DiscoveryRepository =
        org.readaloud.app.data.repository.UnifiedDiscoveryRepository(
            FakeHolder.bookRepository,
            FakeHolder.entitySearchRepository,
            FakeHolder.settingsRepository,
            object : NetworkMonitor {
                override val isOnline: Flow<Boolean> = flowOf(true)
                override val isOnWifiFlow: kotlinx.coroutines.flow.Flow<Boolean> = FakeHolder.wifiOn
                override fun isCurrentlyOnline(): Boolean = true
                override fun isOnWifi(): Boolean = FakeHolder.wifiOn.value
            },
            FakeHolder.playbackRepository,
        )

    @Provides
    @Singleton
    fun provideTrackedWorkRepository():
        org.readaloud.app.domain.repository.TrackedWorkRepository =
        FakeHolder.trackedWorkRepository

    @Provides
    @Singleton
    fun provideExpandedDiscoveryRepository():
        org.readaloud.app.domain.repository.ExpandedDiscoveryRepository =
        FakeHolder.expandedDiscoveryRepository

    @Provides
    @Singleton
    fun providePlaybackRepository(): PlaybackRepository = FakeHolder.playbackRepository

    @Provides
    @Singleton
    fun providePlaybackSessionHolder(): org.readaloud.app.service.PlaybackSessionHolder =
        FakeHolder.playbackSessionHolder

    /**
     * Same pinning pattern as the session holder (F2.3): PlaybackService
     * publishes errors into the holder it was injected with, and the service
     * outlives a test - one process-wide instance keeps the service and the
     * tests on the same error state. Cleared on [FakeHolder.reset].
     */
    @Provides
    @Singleton
    fun providePlaybackErrorHolder(): org.readaloud.app.service.PlaybackErrorHolder =
        FakeHolder.playbackErrorHolder

    @Provides
    @Singleton
    fun provideDownloadRepository(): DownloadRepository = FakeHolder.downloadRepository

    @Provides
    @Singleton
    fun provideSettingsRepository(): SettingsRepository = FakeHolder.settingsRepository

    /**
     * The digest scheduler's scope is the test graph's own (see
     * [FakeHolder.digestSchedulerScopeView]): the binding is ONE pinned view
     * whose context resolves [FakeHolder.digestSchedulerScope]'s CURRENT
     * value at every launch, so a scheduler created under this component
     * (Hilt builds one per test method, and `hiltRule.inject()` in a
     * `@Before` can precede that test's [FakeHolder.reset]) keeps working
     * after [FakeHolder.reset] swaps in the fresh scope - and every test
     * still starts with an empty scheduler scope.
     */
    @Provides
    @Singleton
    @org.readaloud.app.di.DigestSchedulerScope
    fun provideDigestSchedulerScope(): kotlinx.coroutines.CoroutineScope =
        FakeHolder.digestSchedulerScopeView

    @Provides
    @Singleton
    fun provideServerCopyRepository(): org.readaloud.app.domain.repository.ServerCopyRepository =
        FakeHolder.serverCopyRepository

    @Provides
    @Singleton
    fun provideFollowRepository(): org.readaloud.app.domain.repository.FollowRepository =
        FakeHolder.followRepository

    @Provides
    @Singleton
    fun provideSavedSearchRepository(): org.readaloud.app.domain.repository.SavedSearchRepository =
        FakeHolder.savedSearchRepository

    @Provides
    @Singleton
    fun provideEntitySearchRepository(): org.readaloud.app.domain.repository.EntitySearchRepository =
        FakeHolder.entitySearchRepository

    /**
     * The updates feed runs on the fake: no scan, no source request.
     */
    @Provides
    @Singleton
    fun provideUpdateRepository(): org.readaloud.app.domain.repository.UpdateRepository =
        FakeHolder.updateRepository

    @Provides
    @Singleton
    fun provideFollowCoverSource(bookDao: BookDao): FollowCoverSource = RoomFollowCoverSource(bookDao)

    @Provides
    @Singleton
    fun provideStoredUpdateCountSource(): StoredUpdateCountSource = object : StoredUpdateCountSource {
        override fun storedCount(): Flow<Int> =
            FakeHolder.updateRepository.events.map { list -> list.size }
    }

    @Provides
    @Singleton
    fun provideEnrichmentRepository(): org.readaloud.app.domain.repository.EnrichmentRepository =
        FakeHolder.enrichmentRepository

    /**
     * Series tracking stays REAL in the E2E graph: RoomSeriesRepository over
     * the test graph's database. That database is ONE in-memory instance,
     * pinned on [FakeHolder.database] by [FakePersistenceModule] and emptied
     * in [FakeHolder.reset], so the series UI asserts against rows written in
     * memory and nothing is ever read from or left on disk.
     */
    @Provides
    @Singleton
    fun provideSeriesRepository(
        database: org.readaloud.app.data.local.db.ReadAloudDatabase,
    ): org.readaloud.app.domain.repository.SeriesRepository =
        org.readaloud.app.data.repository.RoomSeriesRepository(
            database.seriesDao(),
            database.workStateDao(),
        )

    // The real AbsClient / SecureSecretStore stay in the test graph, so the
    // stores and cipher they need must be provided here too (SettingsModule is
    // replaced by this module in tests). Both stores are pinned on FakeHolder
    // like the database: the ABS classes in the graph under test (AbsClient,
    // AbsConnectionManager, the bootstrap) must see the same storage across
    // the per-method Hilt components and the long-lived PlaybackService, and
    // PlaybackService outlives the tests - its injected AbsClient reads the
    // secrets store, so a per-component in-memory store would leave the
    // service reading the instance of the test that first started it.
    @Provides
    @Singleton
    fun provideSettingsDataStore(): DataStore<Preferences> = FakeHolder.settingsDataStore

    @Provides
    @Singleton
    @org.readaloud.app.di.SecretsDataStore
    fun provideSecretsDataStore(): DataStore<Preferences> = FakeHolder.secretsDataStore

    // The ABS session plumbing is shared with PlaybackService (F3.1: it calls
    // awaitReady() before the queue build), so token holder, host holder and
    // the bootstrap are pinned on FakeHolder for the same reason as the
    // session holder: every per-method component and the service must resolve
    // the SAME instances, and reset() clears them between tests.
    @Provides
    @Singleton
    fun provideAbsTokenHolder(): org.readaloud.app.data.remote.abs.AbsTokenHolder =
        FakeHolder.absTokenHolder

    @Provides
    @Singleton
    fun provideAbsHostHolder(): org.readaloud.app.data.remote.abs.AbsHostHolder =
        FakeHolder.absHostHolder

    @Provides
    @Singleton
    fun provideAbsSessionBootstrap(): org.readaloud.app.data.remote.abs.AbsSessionBootstrap =
        FakeHolder.absSessionBootstrap

    @Provides
    @Singleton
    fun provideSecretCipher(): org.readaloud.app.data.local.prefs.SecretCipher =
        org.readaloud.app.data.local.prefs.AndroidSecretCipher()

    @Provides
    @Singleton
    fun provideNetworkMonitor(): NetworkMonitor = object : NetworkMonitor {
        override val isOnline: Flow<Boolean> = flowOf(true)
        override val isOnWifiFlow: kotlinx.coroutines.flow.Flow<Boolean> = FakeHolder.wifiOn
        override fun isCurrentlyOnline(): Boolean = true
        override fun isOnWifi(): Boolean = FakeHolder.wifiOn.value
    }

    // --- Discovery stores and external adapters (discovery design 3/8): the
    // REAL Room implementations over the pinned in-memory database, and an
    // EMPTY external-provider set — no networked provider exists in the
    // deterministic E2E graph unless a test installs a scripted fake. ---

    @Provides
    @Singleton
    fun provideRecommendationFeedbackRepository(
        database: org.readaloud.app.data.local.db.ReadAloudDatabase,
    ): org.readaloud.app.domain.repository.RecommendationFeedbackRepository =
        org.readaloud.app.data.repository.RoomRecommendationFeedbackRepository(
            database.recommendationFeedbackDao(),
            object : org.readaloud.app.util.DiscoveryClock {
                override fun nowEpochMs(): Long = System.currentTimeMillis()
            },
        )

    @Provides
    @Singleton
    fun provideProviderObservationRepository(
        database: org.readaloud.app.data.local.db.ReadAloudDatabase,
    ): org.readaloud.app.domain.repository.ProviderObservationRepository =
        org.readaloud.app.data.repository.RoomProviderObservationRepository(
            database.providerObservationDao(),
            object : org.readaloud.app.util.DiscoveryClock {
                override fun nowEpochMs(): Long = System.currentTimeMillis()
            },
        )

    @Provides
    @Singleton
    fun provideExternalCatalogRepositories(): Set<org.readaloud.app.domain.repository.ExternalCatalogRepository> =
        setOf(FakeHolder.scriptedExternalCatalog)

    @Provides
    @Singleton
    @dagger.multibindings.IntoSet
    fun provideScriptedExternalChartRepository(): org.readaloud.app.domain.repository.ExternalChartRepository =
        FakeHolder.scriptedExternalCharts

    @Provides
    @Singleton
    fun provideRatingFeeds(): org.readaloud.app.data.repository.PublicRatingFeeds =
        org.readaloud.app.data.repository.PublicRatingFeeds { provider, market ->
            FakeHolder.scriptedExternalCharts.ratings(provider, market)
        }

    @Provides
    @Singleton
    fun provideExternalChartsLoader(
        impl: org.readaloud.app.data.repository.DefaultExternalChartsLoader,
    ): org.readaloud.app.domain.repository.ExternalChartsLoader = impl

    @Provides
    @Singleton
    fun provideLiveRatingLookup(): org.readaloud.app.data.repository.LiveRatingLookup =
        FakeHolder.liveRatingLookup

    @Provides
    @Singleton
    fun provideIaNewReleaseAvailability(): org.readaloud.app.data.repository.IaNewReleaseAvailability =
        object : org.readaloud.app.data.repository.IaNewReleaseAvailability {
            override fun hasApprovedCollections(): Boolean = FakeHolder.iaManifestAvailable
        }

    @Provides
    @Singleton
    fun provideDiscoveryClock(): org.readaloud.app.util.DiscoveryClock =
        FakeHolder.chartsClock
}

/**
 * Shared fake instances across a test class run. Tests reset them in @Before
 * via [FakeHolder.reset].
 */
object FakeHolder {
    val bookRepository = FakeBookRepository()
    val playbackRepository = FakePlaybackRepository()
    val downloadRepository = FakeDownloadRepository()
    val settingsRepository = FakeSettingsRepository()
    val serverCopyRepository = FakeServerCopyRepository()
    val followRepository = FakeFollowRepository()
    val savedSearchRepository = FakeSavedSearchRepository()
    val entitySearchRepository = FakeEntitySearchRepository()
    val updateRepository = FakeUpdateRepository()
    val enrichmentRepository = FakeEnrichmentRepository()
    val expandedDiscoveryRepository = FakeExpandedDiscoveryRepository()
    val trackedWorkRepository = FakeTrackedWorkRepository()
    val liveRatingLookup = FakeLiveRatingLookup()

    @Volatile
    var iaManifestAvailable: Boolean = true

    /**
     * F9.3: the test graph's search cache DAO override. A test that needs
     * the pruning to FAIL (UpdatesScanWorker's contained-failure path) swaps
     * in a throwing DAO; [reset] clears it so the next test resolves the
     * real Room DAO again.
     */
    var searchCacheDaoOverride: org.readaloud.app.data.local.db.dao.SearchCacheDao? = null

    /**
     * The notification-permission seam (F8.1 review), pinned like the other
     * fakes: tests drive the digest delivery's permission decision with this
     * instead of the device's runtime permission - revoking a granted
     * permission kills the app process, which takes the in-process
     * instrumentation down with it. [reset] restores the postable default.
     */
    val notificationPermission = FakeNotificationPermission()

    /**
     * The session holder is pinned to ONE process-wide instance for the test
     * graph: Hilt creates a test component per test method, while
     * PlaybackService outlives a single test and was injected under the
     * component of the test that first started it. A global instance keeps
     * the service and every test on one holder (the fakes already share
     * state this way). Cleared on [reset] for isolation between classes.
     */
    val playbackSessionHolder = org.readaloud.app.service.PlaybackSessionHolder()

    /**
     * The ONE error holder of the test graph, pinned like
     * [playbackSessionHolder]: the long-lived service publishes into it, so
     * every test component must resolve to this instance. Cleared on [reset].
     */
    val playbackErrorHolder = org.readaloud.app.service.PlaybackErrorHolder()

    /**
     * The ONE database of the test graph (review remediation plan F0.3, T5):
     * in memory, created on first use, pinned here for the same reason as
     * [playbackSessionHolder] - Hilt builds a component per test method, but
     * code that outlives a test keeps the database it was given, so all of it
     * must resolve to this one instance. Emptied with `clearAllTables()` in
     * [reset]; never closed, never on disk.
     *
     * Built without `allowMainThreadQueries()`, like the production database:
     * a main-thread query that would crash in the app crashes here too.
     */
    private var databaseOrNull: org.readaloud.app.data.local.db.ReadAloudDatabase? = null

    /** The scripted external provider (no network; request log for privacy journeys). */
    val scriptedExternalCatalog = ScriptedExternalCatalogRepository()

    /** The scripted external chart provider (no network; Popular lane rows). */
    val scriptedExternalCharts = ScriptedExternalChartRepository()

    @Volatile
    var chartsClockSkewMs: Long = 0L

    /**
     * The ONE chart-clock of the test graph: the real loader's 30-minute TTL
     * cache is keyed by storefront, and a test's VM-initialization load (the
     * activity launches BEFORE the @Before reset, under the previous test's
     * leftover settings) can pre-populate it. [reset] advances the epoch past
     * the TTL so every load after a reset recomposes from the scripted
     * provider — deterministic recording, retention and outage journeys.
     */
    val chartsClock = object : org.readaloud.app.util.DiscoveryClock {
        override fun nowEpochMs(): Long = System.currentTimeMillis() + chartsClockSkewMs
    }

    val database: org.readaloud.app.data.local.db.ReadAloudDatabase
        get() = synchronized(this) {
            databaseOrNull ?: androidx.room.Room.inMemoryDatabaseBuilder(
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext,
                org.readaloud.app.data.local.db.ReadAloudDatabase::class.java,
            ).build().also { databaseOrNull = it }
        }

    /**
     * The ONE updates DataStore of the test graph (scan baseline), in memory;
     * [reset] restores it to empty. Not rebuilt by [reset] on purpose: whatever
     * outlives a test keeps the instance it was given.
     */
    val updatesDataStore = InMemoryPreferencesDataStore()

    /**
     * The ONE digest-scheduler scope of the test graph (H22 review): the
     * injected [@DigestSchedulerScope] CoroutineScope. [reset] cancels and
     * JOINS it, so a reschedule coroutine launched for one test can never
     * land inside the next test's fresh WorkManager database; every later
     * test component receives the fresh scope.
     */
    @kotlin.jvm.Volatile
    var digestSchedulerScope: kotlinx.coroutines.CoroutineScope =
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
        )
        private set

    /**
     * What the test graph INJECTS under the digest-scheduler-scope qualifier
     * ([org.readaloud.app.di.DigestSchedulerScope]): one stable scope view
     * whose context resolves [digestSchedulerScope]'s CURRENT value at every
     * launch. A scheduler (or any other consumer) created under an earlier
     * test's component - `hiltRule.inject()` can precede that test's
     * [reset] - therefore keeps launching onto the live scope after [reset]
     * swaps it, instead of holding the cancelled one. (The swap itself stays
     * visible to code that reads [digestSchedulerScope] directly, like
     * [reset] and the scheduler tests.)
     */
    val digestSchedulerScopeView: kotlinx.coroutines.CoroutineScope =
        object : kotlinx.coroutines.CoroutineScope {
            override val coroutineContext: kotlin.coroutines.CoroutineContext
                get() = digestSchedulerScope.coroutineContext
        }

    /**
     * The ONE settings store of the test graph: the real ABS classes in the
     * graph (client, connection manager, session bootstrap) read and write it.
     * Pinned for the same reason as the database: Hilt builds a component per
     * test method, while code that outlives a test (PlaybackService) keeps the
     * instance it was given. Emptied in [reset].
     */
    val settingsDataStore = InMemoryPreferencesDataStore()

    /**
     * The live Wi-Fi state of the fake NetworkMonitor (F4.9): the copy
     * queue's "Waiting for Wi-Fi" tests flip this.
     */
    val wifiOn = kotlinx.coroutines.flow.MutableStateFlow(true)

    /**
     * Every ForegroundInfo the workers asked for (the fake foreground starter
     * captures them - F4.11 "ForegroundInfo set"). Cleared in [reset].
     */
    val foregroundInfos = mutableListOf<androidx.work.ForegroundInfo>()

    /** The ONE secrets store (ABS password + token), pinned and emptied likewise. */
    val secretsDataStore = InMemoryPreferencesDataStore()

    val absTokenHolder = org.readaloud.app.data.remote.abs.AbsTokenHolder()

    val absHostHolder = org.readaloud.app.data.remote.abs.AbsHostHolder()

    /**
     * The ONE session bootstrap (F3.1): the long-lived PlaybackService calls
     * awaitReady() on it. Built over the pinned stores so a restore in one
     * test's component is visible everywhere; [reset] forgets the recorded
     * outcome so the next test restores against its own fresh storage.
     */
    val absSessionBootstrap = org.readaloud.app.data.remote.abs.AbsSessionBootstrap(
        absTokenHolder,
        absHostHolder,
        org.readaloud.app.data.local.prefs.SecureSecretStore(
            secretsDataStore,
            org.readaloud.app.data.local.prefs.AndroidSecretCipher(),
        ),
        settingsDataStore,
    )

    fun reset() {
        YoutubeTestClientHolder.client = null
        // The digest scheduler's scope goes first: cancel and JOIN it, so no
        // reschedule coroutine of an earlier test survives into this test
        // (it would read the just-reset settings and touch this test's fresh
        // WorkManager). Blocking .get()s of WorkManager futures resolve at
        // once under the test rule's synchronous executor, so the join is
        // bounded in practice.
        kotlinx.coroutines.runBlocking {
            val job = digestSchedulerScope.coroutineContext[kotlinx.coroutines.Job]
                as kotlinx.coroutines.CompletableJob
            job.cancel()
            job.join()
        }
        digestSchedulerScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
        )
        // Persistence: both stores exist for the whole process, so each test
        // starts from empty tables and preferences. A test that never reached
        // the database never created it; reset() must not be the first to.
        val database = synchronized(this) { databaseOrNull }
        database?.let { kotlinx.coroutines.runBlocking { it.clearAllTables() } }
        searchCacheDaoOverride = null
        kotlinx.coroutines.runBlocking {
            updatesDataStore.updateData { androidx.datastore.preferences.core.emptyPreferences() }
            settingsDataStore.updateData { androidx.datastore.preferences.core.emptyPreferences() }
        wifiOn.value = true
        foregroundInfos.clear()
            secretsDataStore.updateData { androidx.datastore.preferences.core.emptyPreferences() }
            // ABS session: forget the restore outcome of the previous test so
            // the next test's fresh stores are migrated/restored again.
            absSessionBootstrap.resetForTest()
            absTokenHolder.set(null)
            absHostHolder.set(null)
        }
        followRepository.resetAll()
        savedSearchRepository.resetAll()
        scriptedExternalCatalog.reset()
        scriptedExternalCharts.reset()
        // Advance the chart clock past the loader TTL: a pre-reset VM-init
        // load may have cached a composition; every load after this reset
        // must recompose from the scripted provider (see chartsClock).
        chartsClockSkewMs += 31 * 60 * 1000L
        entitySearchRepository.resetAll()
        updateRepository.resetAll()
        enrichmentRepository.resetAll()
        expandedDiscoveryRepository.resetAll()
        trackedWorkRepository.resetAll()
        liveRatingLookup.reset()
        iaManifestAvailable = true
        notificationPermission.reset()
        bookRepository.run {
            resetFederation()
            books.clear()
            books.addAll(org.readaloud.app.testing.fakeBooks)
            bookmarked.clear()
            bookmarkedBooks.value = emptyList()
            searchResults = books
            detailsToReturn = null
            throwOnSearch = null
            throwOnDetails = null
            lastSearchQuery = null
            searchQueries.clear()
            detailsCalls.clear()
            detailsDelegate = null
            absDelegate = null
            iaDelegate = null
        }
        playbackSessionHolder.clear()
        playbackErrorHolder.clear()
        // The exit-save probe observes the holder AT save time (finding 17).
        playbackRepository.holderStillSet = { playbackSessionHolder.current.value != null }
        settingsRepository.state.value = org.readaloud.app.domain.model.AppSettings()
        settingsRepository.lastDigestAt = null
        serverCopyRepository.resetAll()
        playbackRepository.resetAll()
        downloadRepository.run {
            downloads.value = emptyList()
            stats.value = org.readaloud.app.domain.model.CacheStats(
                usedBytes = 0,
                limitBytes = org.readaloud.app.domain.model.AppSettings.DEFAULT_CACHE_LIMIT_BYTES,
                bookCount = 0,
            )
            cancelledBooks.clear()
            deletedBooks.clear()
            pinnedBooks.clear()
            workStates.value = emptyList()
            retriedUnits.clear()
            retriedChains.clear()
        }
    }
}