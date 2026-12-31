// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.EnrichmentDao
import org.readaloud.app.data.local.db.dao.FollowDao
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.dao.SavedSearchDao
import org.readaloud.app.data.local.db.dao.ScanSeenDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.dao.SeriesDao
import org.readaloud.app.data.local.db.dao.ServerCopyDao
import org.readaloud.app.data.local.db.dao.TrackedWorkDao
import org.readaloud.app.data.local.db.dao.UpdateEventDao
import org.readaloud.app.data.local.db.dao.WorkStateDao
import org.readaloud.app.di.DatabaseModule
import org.readaloud.app.di.UpdatesDataStore
import org.readaloud.app.di.UpdatesModule

/**
 * Test persistence (review remediation plan F0.3, finding T5).
 *
 * Replaces [DatabaseModule] and [UpdatesModule] so the test graph never
 * touches the on-disk database or the on-disk `update_prefs` DataStore:
 * everything that still runs for real in a test (the series repository,
 * workers, the real repositories wired as delegates) reads and writes memory.
 *
 * Hilt builds a NEW SingletonComponent for every test method, while objects
 * that outlive a test (the long-running PlaybackService, a WorkManager) keep
 * the instances of the component that created them. The database and the
 * DataStore are therefore pinned to single process-wide instances on
 * [FakeHolder] and emptied in [FakeHolder.reset], exactly like the session
 * holder: every per-method component, and the service, share one store.
 *
 * Every binding of the replaced modules is reproduced here; the DAOs derive
 * from the pinned database, so an injected DAO and [FakeHolder.database] are
 * the same tables.
 */
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [DatabaseModule::class, UpdatesModule::class],
)
@Module
object FakePersistenceModule {

    @Provides
    @Singleton
    fun provideDatabase(): ReadAloudDatabase = FakeHolder.database

    @Provides
    fun provideBookDao(database: ReadAloudDatabase): BookDao = database.bookDao()

    @Provides
    fun provideChapterDao(database: ReadAloudDatabase): ChapterDao = database.chapterDao()

    @Provides
    fun providePlaybackPositionDao(database: ReadAloudDatabase): PlaybackPositionDao =
        database.playbackPositionDao()

    @Provides
    fun provideSearchCacheDao(database: ReadAloudDatabase): SearchCacheDao =
        org.readaloud.app.testing.FakeHolder.searchCacheDaoOverride
            ?: database.searchCacheDao()

    @Provides
    fun provideServerCopyDao(database: ReadAloudDatabase): ServerCopyDao =
        database.serverCopyDao()

    @Provides
    fun provideFollowDao(database: ReadAloudDatabase): FollowDao = database.followDao()

    @Provides
    fun provideSavedSearchDao(database: ReadAloudDatabase): SavedSearchDao =
        database.savedSearchDao()

    @Provides
    fun provideSeriesDao(database: ReadAloudDatabase): SeriesDao = database.seriesDao()

    @Provides
    fun provideWorkStateDao(database: ReadAloudDatabase): WorkStateDao = database.workStateDao()

    @Provides
    fun provideUpdateEventDao(database: ReadAloudDatabase): UpdateEventDao =
        database.updateEventDao()

    @Provides
    fun provideEnrichmentDao(database: ReadAloudDatabase): EnrichmentDao =
        database.enrichmentDao()

    @Provides
    fun provideTrackedWorkDao(database: ReadAloudDatabase): TrackedWorkDao =
        database.trackedWorkDao()

    @Provides
    fun provideScanSeenDao(database: ReadAloudDatabase): ScanSeenDao =
        database.scanSeenDao()

    // Discovery stores (discovery design sections 2/8): the real Room
    // implementations over the pinned in-memory database.
    @Provides
    fun provideRecommendationFeedbackDao(database: ReadAloudDatabase): org.readaloud.app.data.local.db.dao.RecommendationFeedbackDao =
        database.recommendationFeedbackDao()

    @Provides
    fun provideProviderObservationDao(database: ReadAloudDatabase): org.readaloud.app.data.local.db.dao.ProviderObservationDao =
        database.providerObservationDao()

    @Provides
    @Singleton
    @UpdatesDataStore
    fun provideUpdatesDataStore(): DataStore<Preferences> = FakeHolder.updatesDataStore

    /**
     * Fakes the replaced [UpdatesModule]'s notification-permission binding:
     * the digest tests flip [FakeHolder.notificationPermission] instead of
     * the device's runtime permission (revoking a granted permission kills
     * the app process - F8.1 review).
     */
    @Provides
    @Singleton
    fun provideNotificationPermission():
        org.readaloud.app.data.notifications.NotificationPermission =
        FakeHolder.notificationPermission
}
