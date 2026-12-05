package org.readaloud.app.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ReadAloudDatabase =
        Room.databaseBuilder(context, ReadAloudDatabase::class.java, ReadAloudDatabase.NAME)
            .build()

    @Provides
    fun provideBookDao(database: ReadAloudDatabase): BookDao = database.bookDao()

    @Provides
    fun provideChapterDao(database: ReadAloudDatabase): ChapterDao = database.chapterDao()

    @Provides
    fun providePlaybackPositionDao(database: ReadAloudDatabase): PlaybackPositionDao =
        database.playbackPositionDao()

    @Provides
    fun provideSearchCacheDao(database: ReadAloudDatabase): SearchCacheDao =
        database.searchCacheDao()
}