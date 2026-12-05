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
import org.readaloud.app.data.repository.LibriVoxBookRepository
import org.readaloud.app.data.repository.RoomPlaybackRepository
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.domain.repository.PlaybackRepository
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindBookRepository(impl: LibriVoxBookRepository): BookRepository

    @Binds
    @Singleton
    abstract fun bindPlaybackRepository(impl: RoomPlaybackRepository): PlaybackRepository

    @Binds
    @Singleton
    abstract fun bindDownloadRepository(impl: DownloadRepositoryImpl): DownloadRepository

    companion object {
        @Provides
        @Singleton
        fun provideNetworkMonitor(@ApplicationContext context: Context): NetworkMonitor =
            ConnectivityManagerNetworkMonitor(context)
    }
}