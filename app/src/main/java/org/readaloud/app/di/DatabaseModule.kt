package org.readaloud.app.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
import org.readaloud.app.data.local.db.dao.ServerCopyDao

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    /** Phase 9: add server_copies without touching existing data (real installs at v1). */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE `server_copies` (`book_key` TEXT NOT NULL, `item_id` TEXT, " +
                    "`status` TEXT NOT NULL, `copied_at` INTEGER, `book_id` TEXT NOT NULL DEFAULT '', " +
                    "`source` TEXT NOT NULL DEFAULT '', `title` TEXT NOT NULL DEFAULT '', " +
                    "`author` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`book_key`))",
            )
        }
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ReadAloudDatabase =
        Room.databaseBuilder(context, ReadAloudDatabase::class.java, ReadAloudDatabase.NAME)
            .addMigrations(MIGRATION_1_2)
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

    @Provides
    fun provideServerCopyDao(database: ReadAloudDatabase): ServerCopyDao =
        database.serverCopyDao()
}