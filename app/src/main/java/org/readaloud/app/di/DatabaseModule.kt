// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
import org.readaloud.app.data.local.db.SafetyCopyOpenHelperFactory
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.FollowDao
import org.readaloud.app.data.local.db.dao.SavedSearchDao
import org.readaloud.app.data.local.db.dao.SeriesDao
import org.readaloud.app.data.local.db.dao.EnrichmentDao
import org.readaloud.app.data.local.db.dao.TrackedWorkDao
import org.readaloud.app.data.local.db.dao.UpdateEventDao
import org.readaloud.app.data.local.db.dao.WorkStateDao
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.dao.ScanSeenDao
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

    /**
     * Phase 13: series tracking and work states. Additive new tables only;
     * nothing existing is touched. Index name matches Room's generated
     * `index_<table>_<cols>` convention so schema validation passes.
     */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE `series` (`id` TEXT NOT NULL, `source` TEXT NOT NULL, " +
                    "`external_id` TEXT NOT NULL, `name` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`id`))",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX `index_series_source_external_id` ON `series` " +
                    "(`source`,`external_id`)",
            )
            db.execSQL(
                "CREATE TABLE `series_books` (`series_id` TEXT NOT NULL, `book_source` TEXT NOT NULL, " +
                    "`book_id` TEXT NOT NULL, `position` TEXT, `order_index` INTEGER NOT NULL, " +
                    "`added_at` INTEGER NOT NULL, PRIMARY KEY(`series_id`,`book_source`,`book_id`))",
            )
            db.execSQL(
                "CREATE TABLE `work_states` (`work_key` TEXT NOT NULL, `read_elsewhere` INTEGER NOT NULL, " +
                    "`updated_at` INTEGER NOT NULL, PRIMARY KEY(`work_key`))",
            )
        }
    }

    /**
     * Phase 13: the provider series identity on `books` (the ABS series id),
     * so a cached book can address its series. Additive nullable column;
     * nothing existing is touched.
     */
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `books` ADD COLUMN `series_id` TEXT")
        }
    }

    /**
     * Phase 15: Your Updates. Additive new table only; nothing existing is
     * touched. Event ids are deterministic (source:book:reason kind), so a
     * rescan never duplicates an event or resets its seen/dismissed state.
     */
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE `update_events` (`id` TEXT NOT NULL, `book_source` TEXT NOT NULL, " +
                    "`book_id` TEXT NOT NULL, `title` TEXT NOT NULL, `author` TEXT, " +
                    "`reason_type` TEXT NOT NULL, `reason_label` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, `seen` INTEGER NOT NULL, `dismissed` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`id`))",
            )
        }
    }

    /**
     * Phase 16: enrichment cache with provenance. Additive new table only;
     * nothing existing is touched.
     */
    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE `enrichment` (`book_key` TEXT NOT NULL, `work_key` TEXT, " +
                    "`title` TEXT, `first_publish_year` INTEGER, `source` TEXT NOT NULL, " +
                    "`confidence` TEXT NOT NULL, `verified_at` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`book_key`))",
            )
        }
    }

    /**
     * U6 (unified catalogue design 5.4): tracked works for availability.
     * Additive new table only; nothing existing is touched. Tracking stores
     * the work identity, never recording progress.
     */
    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE `tracked_works` (`work_key` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                    "`author` TEXT, `provider` TEXT NOT NULL, `tracked_at` INTEGER NOT NULL, " +
                    "`last_checked_at` INTEGER, PRIMARY KEY(`work_key`))",
            )
        }
    }

    /**
     * K3 (Knigavuhe provider design 4): the cross-provider series partner on
     * follows. Additive nullable columns only; nothing existing is touched.
     */
    val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `follows` ADD COLUMN `partner_source` TEXT")
            db.execSQL("ALTER TABLE `follows` ADD COLUMN `partner_external_id` TEXT")
            db.execSQL("ALTER TABLE `follows` ADD COLUMN `partner_name` TEXT")
            db.execSQL("ALTER TABLE `follows` ADD COLUMN `partner_resolved_at` INTEGER")
        }
    }

    /**
     * Continue-listing removal (design 4.1): the removal mark on positions.
     * Additive nullable column; existing rows stay active (NULL).
     */
    val MIGRATION_10_11 = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `playback_positions` ADD COLUMN `removed_at` INTEGER")
        }
    }

    /**
     * The unreleased 11 -> 12 migration combines two packages; each block is
     * self-contained.
     *
     * F2 (review findings 5/6): the stale-row marker. The re-cache keeps stale
     * rows only when they are downloaded; from v12 they are MARKED (is_stale
     * = 1 by cacheChapters, 0 for every listing row), so the visible-chapters
     * read path and the continue-listing aggregates can exclude them exactly.
     * Existing rows start unmarked (0): the next re-cache of their book sets
     * the flags.
     *
     * F8: the update scanner's own additions (M45, F8.7/F8.4 review round).
     * Additive only; nothing existing is touched.
     */
    // --- scan_seen / tracked_works (F8): begin ---
    private const val MIGRATION_11_12_CREATE_SCAN_SEEN =
        "CREATE TABLE `scan_seen` (`source` TEXT NOT NULL, `book_id` TEXT NOT NULL, " +
            "`first_seen_at` INTEGER NOT NULL, `last_seen_at` INTEGER NOT NULL, " +
            "PRIMARY KEY(`source`, `book_id`))"

    private const val MIGRATION_11_12_TRACKED_LAST_ATTEMPTED =
        "ALTER TABLE `tracked_works` ADD COLUMN `last_attempted_at` INTEGER"
    // --- scan_seen / tracked_works (F8): end ---

    val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            // --- chapters.is_stale (F2): begin ---
            db.execSQL("ALTER TABLE `chapters` ADD COLUMN `is_stale` INTEGER NOT NULL DEFAULT 0")
            // --- chapters.is_stale (F2): end ---
            // --- scan_seen / tracked_works (F8): begin ---
            // F8.4 (M45): the scan window for sources without `addedAt`. The
            // per-source scan baselines live in the updates DataStore, seeded
            // lazily from the global baseline that is already there on every
            // upgraded install - no data move here. `last_seen_at` is the
            // pruning key (F8.4 review round): a book that keeps its page
            // slot stays in the window.
            db.execSQL(MIGRATION_11_12_CREATE_SCAN_SEEN)
            // F8.7 review round: the recheck ATTEMPT timestamp, so the
            // rotation cannot freeze on a permanently failing source.
            db.execSQL(MIGRATION_11_12_TRACKED_LAST_ATTEMPTED)
            // --- scan_seen / tracked_works (F8): end ---
        }
    }

    /**
     * Yandex Books (plan Y1/Y2, R2): the chapter entitlement boundary, applied
     * on top of the released v12 (F2 is_stale / F8 scan-seen). Additive
     * columns; existing rows default to unlocked/unset, so every other
     * source's behaviour is unchanged.
     */
    val MIGRATION_12_13 = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `chapters` ADD COLUMN `locked` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `chapters` ADD COLUMN `full_duration_ms` INTEGER")
        }
    }

    /**
     * Discovery personalization storage (discovery design sections 2/8).
     * Two additive tables; nothing existing is touched.
     *
     * recommendation_feedback_events: dismissals as events so Undo removes
     * exactly its event and the ranking re-derives weights from the rest.
     *
     * provider_observations: the public-observation cache with per-row
     * expiry (15-min no-match, 7-day ambiguous by matcher version, 24-h
     * listings/charts, 6-h prices). Account-dependent access never lands
     * here.
     */
    val MIGRATION_13_14 = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `recommendation_feedback_events` (`id` TEXT NOT NULL, " +
                    "`targetKind` TEXT NOT NULL, `targetKey` TEXT NOT NULL, `reasonGroupId` TEXT, " +
                    "`recordedAt` INTEGER NOT NULL, `legacyImport` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `provider_observations` (`providerId` TEXT NOT NULL, " +
                    "`market` TEXT NOT NULL, `entityKind` TEXT NOT NULL, `entityId` TEXT NOT NULL, " +
                    "`payloadJson` TEXT NOT NULL, `observedAt` INTEGER NOT NULL, `expiresAt` INTEGER NOT NULL, " +
                    "`matcherVersion` TEXT, PRIMARY KEY(`providerId`, `market`, `entityKind`, `entityId`))",
            )
        }
    }

    val MIGRATION_14_15 = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS library_import_batches (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, source TEXT NOT NULL, " +
                    "importedAt INTEGER NOT NULL, undone INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS library_import_items (" +
                    "batchId INTEGER NOT NULL, library TEXT NOT NULL, identity TEXT NOT NULL, payload TEXT NOT NULL, " +
                    "PRIMARY KEY(batchId, library, identity), " +
                    "FOREIGN KEY(batchId) REFERENCES library_import_batches(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_library_import_items_library_identity " +
                    "ON library_import_items (library, identity)",
            )
        }
    }

    val MIGRATION_15_16 = object : Migration(15, 16) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS library_book_edits (" +
                    "source TEXT NOT NULL, library TEXT NOT NULL, identity TEXT NOT NULL, " +
                    "completion TEXT, rating INTEGER, hasRatingOverride INTEGER NOT NULL, " +
                    "PRIMARY KEY(source, library, identity))",
            )
        }
    }

    val MIGRATION_16_17 = object : Migration(16, 17) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS library_scan_policy (" +
                    "id INTEGER NOT NULL PRIMARY KEY, generation TEXT NOT NULL, state TEXT NOT NULL, " +
                    "recipients TEXT NOT NULL, eligibility TEXT NOT NULL, wifiOnly INTEGER NOT NULL, " +
                    "checked INTEGER NOT NULL, total INTEGER NOT NULL, lastScan INTEGER)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS library_audio_results (" +
                    "holdingId TEXT NOT NULL, recipient TEXT NOT NULL, generation TEXT NOT NULL, " +
                    "checkedAt INTEGER NOT NULL, basis TEXT NOT NULL, state TEXT NOT NULL, recordings TEXT NOT NULL, " +
                    "PRIMARY KEY(holdingId, recipient))",
            )
        }
    }

    val MIGRATION_17_18 = object : Migration(17, 18) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS offline_catalogue (" +
                    "source TEXT NOT NULL, account TEXT NOT NULL, recordingId TEXT NOT NULL, " +
                    "searchText TEXT NOT NULL, genres TEXT NOT NULL, language TEXT, observedAt INTEGER NOT NULL, " +
                    "payload TEXT NOT NULL, PRIMARY KEY(source, account, recordingId))",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_offline_catalogue_source_account_observedAt " +
                    "ON offline_catalogue (source, account, observedAt)",
            )
        }
    }

    val MIGRATION_18_19 = object : Migration(18, 19) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE library_import_items ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS portable_restore_journal (" +
                    "id INTEGER NOT NULL PRIMARY KEY, patch TEXT NOT NULL)",
            )
        }
    }

    val MIGRATION_19_20 = object : Migration(19, 20) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE library_book_edits ADD COLUMN linkedRecording TEXT")
        }
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ReadAloudDatabase =
        Room.databaseBuilder(context, ReadAloudDatabase::class.java, ReadAloudDatabase.NAME)
            .openHelperFactory(SafetyCopyOpenHelperFactory(context, targetVersion = 20))
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20)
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

    @Provides
    fun provideSeriesDao(database: ReadAloudDatabase): SeriesDao = database.seriesDao()

    @Provides
    fun provideWorkStateDao(database: ReadAloudDatabase): WorkStateDao = database.workStateDao()

    @Provides
    fun provideUpdateEventDao(database: ReadAloudDatabase): UpdateEventDao = database.updateEventDao()

    @Provides
    fun provideEnrichmentDao(database: ReadAloudDatabase): EnrichmentDao = database.enrichmentDao()

    @Provides
    fun provideTrackedWorkDao(database: ReadAloudDatabase): TrackedWorkDao = database.trackedWorkDao()

    @Provides
    fun provideScanSeenDao(database: ReadAloudDatabase): ScanSeenDao = database.scanSeenDao()

    @Provides
    fun provideRecommendationFeedbackDao(database: ReadAloudDatabase): org.readaloud.app.data.local.db.dao.RecommendationFeedbackDao =
        database.recommendationFeedbackDao()

    @Provides
    fun provideProviderObservationDao(database: ReadAloudDatabase): org.readaloud.app.data.local.db.dao.ProviderObservationDao =
        database.providerObservationDao()
}