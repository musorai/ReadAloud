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
import org.readaloud.app.data.local.db.dao.FollowDao
import org.readaloud.app.data.local.db.dao.SavedSearchDao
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

    /**
     * Phase 10: additive discovery columns on `books` (language, narrator,
     * narration type, genres JSON, series, the four date kinds, work identity).
     * Nullable with no defaults so existing rows read back as "unknown"; nothing
     * is dropped or altered. Feature tables (follows, saved searches, series,
     * updates, enrichment, feedback) arrive in their own consuming-phase
     * migrations (plan risk D5), so this migration only touches `books`.
     */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `books` ADD COLUMN `language` TEXT")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `language_native` TEXT")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `narrator` TEXT")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `narration_type` TEXT")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `genres` TEXT")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `series_name` TEXT")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `series_position` TEXT")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `published_year` INTEGER")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `release_date` INTEGER")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `added_at` INTEGER")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `first_seen_at` INTEGER")
            db.execSQL("ALTER TABLE `books` ADD COLUMN `work_key` TEXT")
        }
    }

    /**
     * Phase 12: following and saved searches. Additive new tables only; nothing
     * existing is touched. The unique index enforces provider-scoped follow
     * identity (type + source + external_id). Index name matches Room's
     * generated `index_<table>_<cols>` convention so schema validation passes.
     */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE `follows` (`id` TEXT NOT NULL, `type` TEXT NOT NULL, `source` TEXT NOT NULL, " +
                    "`external_id` TEXT NOT NULL, `display_name` TEXT NOT NULL, `followed_at` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`id`))",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_follows_type_source_external_id` ON `follows` " +
                    "(`type`,`source`,`external_id`)",
            )
            db.execSQL(
                "CREATE TABLE `saved_searches` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `query_json` TEXT NOT NULL, " +
                    "`pinned_to_home` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
        }
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ReadAloudDatabase =
        Room.databaseBuilder(context, ReadAloudDatabase::class.java, ReadAloudDatabase.NAME)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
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

    @Provides
    fun provideFollowDao(database: ReadAloudDatabase): FollowDao = database.followDao()

    @Provides
    fun provideSavedSearchDao(database: ReadAloudDatabase): SavedSearchDao = database.savedSearchDao()
}