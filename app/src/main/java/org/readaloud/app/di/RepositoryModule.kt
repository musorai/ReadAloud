// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import org.readaloud.app.data.download.DownloadRepositoryImpl
import org.readaloud.app.data.remote.ConnectivityManagerNetworkMonitor
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.repository.BookRepositoryRouter
import org.readaloud.app.data.repository.RoomFollowCoverSource
import org.readaloud.app.data.repository.RoomPlaybackRepository
import org.readaloud.app.data.repository.RoomStoredUpdateCountSource
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.FollowCoverSource
import org.readaloud.app.domain.repository.PlaybackRepository
import org.readaloud.app.domain.repository.StoredUpdateCountSource
import javax.inject.Qualifier
import javax.inject.Singleton

/**
 * Per-source delegate qualifiers (review remediation plan F2.2): the router
 * takes its repositories BY INTERFACE so JVM tests can build it; without the
 * qualifiers the interface bindings would loop the router back into itself.
 */
@Qualifier annotation class LibriVoxRepository

@Qualifier annotation class AknigaRepository

@Qualifier annotation class AbsRepository

@Qualifier annotation class InternetArchiveRepository

@Qualifier annotation class KnigavuheRepository

@Qualifier annotation class YandexBooksRepository

@Qualifier annotation class LibroFmRepository

@Qualifier annotation class LitresRepository

@Qualifier annotation class YoutubeRepository

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindBookRepository(impl: BookRepositoryRouter): BookRepository

    @Binds
    @Singleton
    @LibriVoxRepository
    abstract fun bindLibriVoxRepository(impl: org.readaloud.app.data.repository.LibriVoxBookRepository): BookRepository

    @Binds
    @Singleton
    @AknigaRepository
    abstract fun bindAknigaRepository(impl: org.readaloud.app.data.repository.AknigaBookRepository): BookRepository

    @Binds
    @Singleton
    @AbsRepository
    abstract fun bindAbsRepository(impl: org.readaloud.app.data.remote.abs.AbsBookRepository): BookRepository

    @Binds
    @Singleton
    @InternetArchiveRepository
    abstract fun bindInternetArchiveRepository(impl: org.readaloud.app.data.repository.InternetArchiveBookRepository): BookRepository

    @Binds
    @Singleton
    @KnigavuheRepository
    abstract fun bindKnigavuheRepository(impl: org.readaloud.app.data.repository.KnigavuheBookRepository): BookRepository

    @Binds
    @Singleton
    @YandexBooksRepository
    abstract fun bindYandexBooksRepository(impl: org.readaloud.app.data.repository.YandexBookRepository): BookRepository

    @Binds
    @Singleton
    @LibroFmRepository
    abstract fun bindLibroFmRepository(impl: org.readaloud.app.data.repository.LibroFmBookRepository): BookRepository

    @Binds
    @Singleton
    @LitresRepository
    abstract fun bindLitresRepository(impl: org.readaloud.app.data.repository.LitresBookRepository): BookRepository

    @Binds
    @Singleton
    @YoutubeRepository
    abstract fun bindYoutubeRepository(impl: org.readaloud.app.data.repository.YouTubeBookRepository): BookRepository

    @Binds
    @Singleton
    abstract fun bindBookCache(
        impl: org.readaloud.app.data.local.RoomBookCache,
    ): org.readaloud.app.data.local.BookCache

    @Binds
    @Singleton
    abstract fun bindDiscoveryRepository(
        impl: org.readaloud.app.data.repository.UnifiedDiscoveryRepository,
    ): org.readaloud.app.domain.repository.DiscoveryRepository

    @Binds
    @Singleton
    abstract fun bindExpandedDiscoveryRepository(
        impl: org.readaloud.app.data.repository.OpenLibraryDiscoveryRepository,
    ): org.readaloud.app.domain.repository.ExpandedDiscoveryRepository

    @Binds
    @Singleton
    abstract fun bindPlaybackRepository(impl: RoomPlaybackRepository): PlaybackRepository

    @Binds
    @Singleton
    abstract fun bindDownloadRepository(impl: DownloadRepositoryImpl): DownloadRepository

    @Binds
    @Singleton
    abstract fun bindServerCopyRepository(
        impl: org.readaloud.app.data.repository.RoomServerCopyRepository,
    ): org.readaloud.app.domain.repository.ServerCopyRepository

    @Binds
    @Singleton
    abstract fun bindFollowRepository(
        impl: org.readaloud.app.data.repository.RoomFollowRepository,
    ): org.readaloud.app.domain.repository.FollowRepository

    @Binds
    @Singleton
    abstract fun bindSavedSearchRepository(
        impl: org.readaloud.app.data.repository.RoomSavedSearchRepository,
    ): org.readaloud.app.domain.repository.SavedSearchRepository

    @Binds
    @Singleton
    abstract fun bindEntitySearchRepository(
        impl: org.readaloud.app.data.repository.EntitySearchRepositoryImpl,
    ): org.readaloud.app.domain.repository.EntitySearchRepository

    @Binds
    @Singleton
    abstract fun bindRecommendationFeedbackRepository(
        impl: org.readaloud.app.data.repository.RoomRecommendationFeedbackRepository,
    ): org.readaloud.app.domain.repository.RecommendationFeedbackRepository

    @Binds
    @Singleton
    abstract fun bindProviderObservationRepository(
        impl: org.readaloud.app.data.repository.RoomProviderObservationRepository,
    ): org.readaloud.app.domain.repository.ProviderObservationRepository

    @Binds
    @Singleton
    abstract fun bindDiscoveryClock(
        impl: org.readaloud.app.util.SystemDiscoveryClock,
    ): org.readaloud.app.util.DiscoveryClock

    @Binds
    @Singleton
    abstract fun bindSeriesRepository(
        impl: org.readaloud.app.data.repository.RoomSeriesRepository,
    ): org.readaloud.app.domain.repository.SeriesRepository

    @Binds
    @Singleton
    abstract fun bindUpdateRepository(
        impl: org.readaloud.app.data.repository.RoomUpdateRepository,
    ): org.readaloud.app.domain.repository.UpdateRepository

    @Binds
    @Singleton
    abstract fun bindFollowCoverSource(impl: RoomFollowCoverSource): FollowCoverSource

    @Binds
    @Singleton
    abstract fun bindStoredUpdateCountSource(impl: RoomStoredUpdateCountSource): StoredUpdateCountSource

    @Binds
    @Singleton
    abstract fun bindEnrichmentRepository(
        impl: org.readaloud.app.data.repository.EnrichmentRepositoryImpl,
    ): org.readaloud.app.domain.repository.EnrichmentRepository

    @Binds
    @Singleton
    abstract fun bindTrackedWorkRepository(
        impl: org.readaloud.app.data.repository.RoomTrackedWorkRepository,
    ): org.readaloud.app.domain.repository.TrackedWorkRepository

    @Binds
    @Singleton
    abstract fun bindLiveRatingLookup(
        impl: org.readaloud.app.data.repository.DefaultLiveRatingLookup,
    ): org.readaloud.app.data.repository.LiveRatingLookup

    @Binds
    @Singleton
    abstract fun bindIaNewReleaseAvailability(
        impl: org.readaloud.app.data.repository.DefaultIaNewReleaseAvailability,
    ): org.readaloud.app.data.repository.IaNewReleaseAvailability

    companion object {
        @Provides
        @Singleton
        fun provideNetworkMonitor(@ApplicationContext context: Context): NetworkMonitor =
            ConnectivityManagerNetworkMonitor(context)

        /**
         * External catalogue adapters (discovery design section 8): one set
         * entry per verified provider; the discovery orchestration filters by
         * storefront and consumes failures per provider. Never part of BookSource.
         */
        @Provides
        @Singleton
        @dagger.multibindings.IntoSet
        fun provideAudibleExternalCatalog(
            impl: org.readaloud.app.data.remote.audible.AudibleCatalogRepository,
        ): org.readaloud.app.domain.repository.ExternalCatalogRepository = impl

        @Provides
        @Singleton
        @dagger.multibindings.IntoSet
        fun provideAppleBooksExternalCatalog(
            impl: org.readaloud.app.data.remote.applebooks.AppleBooksCatalogRepository,
        ): org.readaloud.app.domain.repository.ExternalCatalogRepository = impl

        @Provides
        @Singleton
        @dagger.multibindings.IntoSet
        fun provideAudibleExternalCharts(
            impl: org.readaloud.app.data.remote.audible.AudibleChartRepository,
        ): org.readaloud.app.domain.repository.ExternalChartRepository = impl

        @Provides
        @Singleton
        fun provideRatingFeeds(impl: org.readaloud.app.data.repository.WebsiteRatingFeeds): org.readaloud.app.data.repository.PublicRatingFeeds = impl

        @Provides
        @Singleton
        fun provideExternalChartsLoader(
            impl: org.readaloud.app.data.repository.DefaultExternalChartsLoader,
        ): org.readaloud.app.domain.repository.ExternalChartsLoader = impl

        @Provides
        @Singleton
        fun provideAudibleApi(json: kotlinx.serialization.json.Json): org.readaloud.app.data.remote.audible.AudibleApi =
            org.readaloud.app.data.remote.audible.AudibleApi(json)

        @Provides
        @Singleton
        fun provideAppleBooksApi(json: kotlinx.serialization.json.Json): org.readaloud.app.data.remote.applebooks.AppleBooksApi =
            org.readaloud.app.data.remote.applebooks.AppleBooksApi(json)
    }
}