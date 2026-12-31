// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.di.DatabaseModule
import androidx.room.migration.Migration

/**
 * Migration safety (review remediation plan F1.7/T4, F8.4): ONE
 * MigrationTestHelper case per SHIPPED starting version (1, 2, 3, 8, 9, 10,
 * 11, 13 - versions 4-7 were never in a release), each seeding EVERY table that
 * exists at that version with user-owned data, migrating the full remaining
 * chain to 14 and asserting the rows survive and read back through the DAOs.
 * runMigrationsAndValidate checks the post-migration schema against the
 * exported 14.json, so any migration/entity mismatch fails here rather than
 * at runtime.
 */
@RunWith(AndroidJUnit4::class)
@MediumTest
class MigrationChainTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var helper: MigrationTestHelper

    @Before
    fun setup() {
        helper = MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            ReadAloudDatabase::class.java,
        )
    }

    // --- Seeding: explicit column lists valid at every version that has the table ---

    private fun seedCoreTables(db: androidx.sqlite.db.SupportSQLiteDatabase, from: Int = 1) {
        // v12 adds is_stale (NOT NULL DEFAULT 0); v13 adds locked (NOT NULL)
        // and full_duration_ms. The seeded chapter insert carries the
        // version's NOT NULL columns explicitly.
        val staleColumn = if (from >= 12) ", is_stale" else ""
        val staleValue = if (from >= 12) ", 0" else ""
        val lockedColumns = if (from >= 13) ", locked, full_duration_ms" else ""
        val lockedValues = if (from >= 13) ", 0, NULL" else ""
        db.execSQL(
            "INSERT INTO books (id, source, title, author, genre, description, cover_url, " +
                "duration_ms, source_url, is_bookmarked, is_pinned, last_played_at, cached_at) " +
                "VALUES ('b1', 'LIBRIVOX', 'Old Book', 'Author A', 'Drama', 'desc', 'cover', " +
                "1000, 'src', 1, 1, 999, 1000)",
        )
        // chapters WITH download state: the data the F1 write paths must protect.
        db.execSQL(
            "INSERT INTO chapters (id, book_id, book_source, position, title, audio_url, " +
                "duration_ms, start_offset_ms, is_downloaded, local_path, downloaded_at, url_resolved_at" +
                "$staleColumn$lockedColumns) " +
                "VALUES ('ch1', 'b1', 'LIBRIVOX', 1, 'Chapter One', 'https://example.test/ch1.mp3', " +
                "60000, 0, 1, '/data/downloads/ch1.mp3', 500, 700" +
                "$staleValue$lockedValues)",
        )
        db.execSQL(
            "INSERT INTO playback_positions (book_id, book_source, chapter_id, position_ms, updated_at) " +
                "VALUES ('b1', 'LIBRIVOX', 'ch1', 5000, 12345)",
        )
        db.execSQL(
            "INSERT INTO search_cache (key, source, query, results_json, cached_at) " +
                "VALUES ('k1', 'LIBRIVOX', 'q', '[]', 1000)",
        )
    }

    private fun seedVersionedTables(db: androidx.sqlite.db.SupportSQLiteDatabase, from: Int) {
        if (from >= 2) {
            db.execSQL(
                "INSERT INTO server_copies (book_key, item_id, status, copied_at, book_id, source, title, author) " +
                    "VALUES ('LIBRIVOX:b1', 'item-1', 'COPIED', 1000, 'b1', 'LIBRIVOX', 'Old Book', 'Author A')",
            )
        }
        if (from >= 4) {
            db.execSQL(
                "INSERT INTO follows (id, type, source, external_id, display_name, followed_at) " +
                    "VALUES ('SERIES:KNIGAVUHE:khimerolog', 'SERIES', 'KNIGAVUHE', 'khimerolog', 'Химеролог', 1000)",
            )
            db.execSQL(
                "INSERT INTO saved_searches (id, name, query_json, pinned_to_home, created_at) " +
                    "VALUES ('s1', 'Saved', '{}', 1, 1000)",
            )
        }
        if (from >= 5) {
            db.execSQL(
                "INSERT INTO series (id, source, external_id, name, updated_at) " +
                    "VALUES ('ser1', 'KNIGAVUHE', 'khimerolog', 'Химеролог', 1000)",
            )
            db.execSQL(
                "INSERT INTO series_books (series_id, book_source, book_id, position, order_index, added_at) " +
                    "VALUES ('ser1', 'KNIGAVUHE', 'most-trollejj', '1', 0, 1000)",
            )
            db.execSQL(
                "INSERT INTO work_states (work_key, read_elsewhere, updated_at) " +
                    "VALUES ('/works/OL1W', 1, 1000)",
            )
        }
        if (from >= 7) {
            db.execSQL(
                "INSERT INTO update_events (id, book_source, book_id, title, author, reason_type, " +
                    "reason_label, created_at, seen, dismissed) " +
                    "VALUES ('e1', 'KNIGAVUHE', 'most-trollejj', 'Мост троллей', 'Пратчетт', " +
                    "'NEW_IN_SERIES', 'New in series', 1000, 0, 0)",
            )
        }
        if (from >= 8) {
            db.execSQL(
                "INSERT INTO enrichment (book_key, work_key, title, first_publish_year, source, confidence, verified_at) " +
                    "VALUES ('LIBRIVOX:b1', '/works/OL1W', 'Old Book', 1887, 'openlibrary', 'EXACT', 1000)",
            )
        }
        if (from >= 9) {
            db.execSQL(
                "INSERT INTO tracked_works (work_key, title, author, provider, tracked_at, last_checked_at) " +
                    "VALUES ('/works/OL1W', 'Dune', 'Herbert', 'openlibrary', 1000, NULL)",
            )
        }
    }

    private fun allMigrations(): List<Migration> = listOf(
        DatabaseModule.MIGRATION_1_2,
        DatabaseModule.MIGRATION_2_3,
        DatabaseModule.MIGRATION_3_4,
        DatabaseModule.MIGRATION_4_5,
        DatabaseModule.MIGRATION_5_6,
        DatabaseModule.MIGRATION_6_7,
        DatabaseModule.MIGRATION_7_8,
        DatabaseModule.MIGRATION_8_9,
        DatabaseModule.MIGRATION_9_10,
        DatabaseModule.MIGRATION_10_11,
        DatabaseModule.MIGRATION_11_12,
        DatabaseModule.MIGRATION_12_13,
        DatabaseModule.MIGRATION_13_14,
        DatabaseModule.MIGRATION_14_15,
        DatabaseModule.MIGRATION_15_16,
        DatabaseModule.MIGRATION_16_17,
        DatabaseModule.MIGRATION_17_18,
        DatabaseModule.MIGRATION_18_19,
        DatabaseModule.MIGRATION_19_20,
    )

    private fun migrationsFrom(start: Int): Array<Migration> =
        allMigrations().filter { it.startVersion >= start }.toTypedArray()

    /**
     * Creates a v[start] database, seeds every table that exists there,
     * migrates to the current schema (validated against the exported schema) and opens it
     * through Room. Returns the opened database; the caller asserts and closes.
     */
    private fun migrateFrom(start: Int): ReadAloudDatabase {
        val name = "migration-chain-from-$start"
        val db = helper.createDatabase(name, start)
        seedCoreTables(db, from = start)
        seedVersionedTables(db, start)
        db.close()

        helper.runMigrationsAndValidate(name, 20, true, *migrationsFrom(start))

        return Room.databaseBuilder(context, ReadAloudDatabase::class.java, name)
            .addMigrations(*allMigrations().toTypedArray())
            .build()
    }

    private suspend fun assertCoreDataSurvived(db: ReadAloudDatabase) {
        val book = db.bookDao().getById("b1", "LIBRIVOX")
        assertNotNull("the book row must survive the migration", book)
        assertEquals("Old Book", book!!.title)
        assertEquals(true, book.isBookmarked)
        assertEquals(true, book.isPinned)
        assertEquals(999L, book.lastPlayedAt)

        val chapters = db.chapterDao().getChapters("b1", "LIBRIVOX")
        assertEquals("the chapter row must survive the migration", 1, chapters.size)
        val chapter = chapters.first()
        assertTrue("the download state must survive the migration", chapter.isDownloaded)
        assertEquals("/data/downloads/ch1.mp3", chapter.localPath)
        assertEquals(500L, chapter.downloadedAt)

        val position = db.playbackPositionDao().get("b1", "LIBRIVOX")
        assertNotNull("the playback position must survive the migration", position)
        assertEquals(5000L, position!!.positionMs)
    }

    /**
     * F8.4: `scan_seen` is CREATED by the 11 -> 12 leg, so it exists - empty -
     * after migrating from EVERY shipped version, and the migrated schema
     * serves the window round trip the scanner performs.
     */
    private suspend fun assertScanSeenServesTheWindow(db: ReadAloudDatabase) {
        assertEquals(
            "scan_seen must exist and start empty on a migrated install",
            0,
            db.scanSeenDao().allFor("LIBRIVOX").size,
        )
        db.scanSeenDao().insertIfAbsent(
            listOf(
                org.readaloud.app.data.local.db.entity.ScanSeenEntity(
                    source = "LIBRIVOX",
                    bookId = "b1",
                    firstSeenAt = 1000,
                    lastSeenAt = 1000,
                ),
            ),
        )
        db.scanSeenDao().insertIfAbsent(
            listOf(
                // A rescan of the same window: the original first_seen_at stays.
                org.readaloud.app.data.local.db.entity.ScanSeenEntity(
                    source = "LIBRIVOX",
                    bookId = "b1",
                    firstSeenAt = 2000,
                    lastSeenAt = 2000,
                ),
            ),
        )
        val seen = db.scanSeenDao().allFor("LIBRIVOX")
        assertEquals(1, seen.size)
        assertEquals("b1", seen.single().bookId)
        assertEquals(1000L, seen.single().firstSeenAt)
        // The pruning key follows the book's last sighting (F8.4 review round).
        db.scanSeenDao().touch("LIBRIVOX", listOf("b1"), 5000)
        assertEquals(5000L, db.scanSeenDao().allFor("LIBRIVOX").single().lastSeenAt)
        db.scanSeenDao().pruneOlderThan(3000)
        assertEquals("the refreshed window row must survive the age prune", 1, db.scanSeenDao().allFor("LIBRIVOX").size)
    }

    /**
     * F8.7 review round: `last_attempted_at` is ADDED to tracked_works by the
     * 11 -> 12 leg. Migrated rows read back NULL (never attempted) and the
     * column round-trips through the rotation's attempt write without
     * touching `last_checked_at`.
     */
    private suspend fun assertTrackedWorkAttemptColumnSurvived(db: ReadAloudDatabase) {
        val work = db.trackedWorkDao().get("/works/OL1W")
        assertNotNull("tracked works must survive the migration", work)
        assertNull(
            "a migrated tracked work was never attempted",
            work!!.lastAttemptedAt,
        )
        db.trackedWorkDao().recordAttempt("/works/OL1W", 7000)
        val attempted = db.trackedWorkDao().get("/works/OL1W")!!
        assertEquals(7000L, attempted.lastAttemptedAt)
        assertEquals("the attempt write must not touch last_checked_at", null, attempted.lastCheckedAt)
    }

    @Test
    fun fromVersion1() = runBlocking {
        val db = migrateFrom(1)
        try {
            assertCoreDataSurvived(db)
            assertScanSeenServesTheWindow(db)
            // server_copies was created by 1->2 and must exist (query does not throw).
            assertNull(db.serverCopyDao().get("absent-key"))
            // The v3 discovery columns read back as null for a pre-migration row.
            assertEquals(null, db.bookDao().getById("b1", "LIBRIVOX")!!.language)
            assertEquals(null, db.bookDao().getById("b1", "LIBRIVOX")!!.workKey)
            // The v11 removal mark reads back NULL (active) for a pre-migration row.
            assertEquals(null, db.playbackPositionDao().get("b1", "LIBRIVOX")!!.removedAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun fromVersion2() = runBlocking {
        val db = migrateFrom(2)
        try {
            assertCoreDataSurvived(db)
            assertScanSeenServesTheWindow(db)
            assertNotNull("the server copy must survive the migration", db.serverCopyDao().get("LIBRIVOX:b1"))
        } finally {
            db.close()
        }
    }

    @Test
    fun fromVersion3() = runBlocking {
        val db = migrateFrom(3)
        try {
            assertCoreDataSurvived(db)
            assertScanSeenServesTheWindow(db)
            assertNotNull(db.serverCopyDao().get("LIBRIVOX:b1"))
            assertEquals(null, db.bookDao().getById("b1", "LIBRIVOX")!!.seriesId) // added at 5->6
            // saved_searches is CREATED by 3->4; a v3 install migrates with an
            // empty table (the query itself proves the table exists).
            assertNull(db.savedSearchDao().getById("s1"))
        } finally {
            db.close()
        }
    }

    @Test
    fun fromVersion8() = runBlocking {
        val db = migrateFrom(8)
        try {
            assertCoreDataSurvived(db)
            assertScanSeenServesTheWindow(db)
            assertNotNull("the follow must survive the migration", db.followDao().get("SERIES", "KNIGAVUHE", "khimerolog"))
            assertNotNull(db.savedSearchDao().getById("s1"))
            assertNotNull(db.seriesDao().get("ser1"))
            assertEquals(1, db.seriesDao().getBooks("ser1").size)
            assertNotNull(db.workStateDao().get("/works/OL1W"))
            assertNotNull(db.updateEventDao().get("e1"))
            assertNotNull(db.enrichmentDao().get("LIBRIVOX:b1"))
            assertEquals(null, db.followDao().get("SERIES", "KNIGAVUHE", "khimerolog")!!.partnerSource)
        } finally {
            db.close()
        }
    }

    @Test
    fun fromVersion9() = runBlocking {
        val db = migrateFrom(9)
        try {
            assertCoreDataSurvived(db)
            assertScanSeenServesTheWindow(db)
            assertNotNull("tracked works must survive the migration", db.trackedWorkDao().get("/works/OL1W"))
            assertNotNull(db.enrichmentDao().get("LIBRIVOX:b1"))
            assertEquals(null, db.playbackPositionDao().get("b1", "LIBRIVOX")!!.removedAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun fromVersion10() = runBlocking {
        val db = migrateFrom(10)
        try {
            assertCoreDataSurvived(db)
            assertScanSeenServesTheWindow(db)
            val follow = db.followDao().get("SERIES", "KNIGAVUHE", "khimerolog")
            assertNotNull(follow)
            assertEquals(null, follow!!.partnerSource)
            assertEquals(null, db.playbackPositionDao().get("b1", "LIBRIVOX")!!.removedAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun fromVersion11() = runBlocking {
        // The F8.4 leg and the Yandex step: an 11 -> 13 walk on a fully-seeded
        // v11 install (0.3.x users updating straight to this release).
        val db = migrateFrom(11)
        try {
            assertCoreDataSurvived(db)
            assertEntitlementColumnsDefaulted(db)
            assertScanSeenServesTheWindow(db)
            assertTrackedWorkAttemptColumnSurvived(db)
            val follow = db.followDao().get("SERIES", "KNIGAVUHE", "khimerolog")
            assertNotNull(follow)
            assertEquals(null, follow!!.partnerSource)
            assertEquals(null, db.playbackPositionDao().get("b1", "LIBRIVOX")!!.removedAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun fromVersion12() = runBlocking {
        // The 12 -> 13 step (Yandex Books, plan Y1/Y2 R2): chapters gain
        // `locked` (default 0) and `full_duration_ms` (NULL). Every existing
        // row stays unlocked, so no other source's playback or downloads
        // change, and all user data survives.
        val name = "migration-chain-from-12"
        val db = helper.createDatabase(name, 12)
        seedCoreTables(db)
        seedVersionedTables(db, 12)
        db.close()
        helper.runMigrationsAndValidate(name, 20, true, *migrationsFrom(12))

        val room = Room.databaseBuilder(context, ReadAloudDatabase::class.java, name)
            .addMigrations(*allMigrations().toTypedArray())
            .build()
        try {
            assertCoreDataSurvived(room)
            assertScanSeenServesTheWindow(room)
            assertTrackedWorkAttemptColumnSurvived(room)
            assertNotNull(room.trackedWorkDao().get("/works/OL1W"))
            assertNotNull(room.updateEventDao().get("e1"))
            assertNotNull(room.serverCopyDao().get("LIBRIVOX:b1"))
            assertEntitlementColumnsDefaulted(room)
        } finally {
            room.close()
        }
    }

    /** After 12 -> 13 every pre-existing chapter is unlocked with no full duration. */
    private suspend fun assertEntitlementColumnsDefaulted(db: ReadAloudDatabase) {
        val chapters = db.chapterDao().getChapters("b1", "LIBRIVOX")
        assertTrue("the seeded chapters survive the 12 -> 13 step", chapters.isNotEmpty())
        assertTrue("pre-existing chapters are never locked", chapters.none { it.locked })
        assertTrue("pre-existing chapters carry no full duration", chapters.all { it.fullDurationMs == null })
    }

    @Test
    fun fromVersion11GainsTheStaleMarker() = runBlocking {
        // The 11 -> 12 step: chapters gain is_stale (default 0 - unmarked);
        // every seeded row reads back visible.
        val name = "migration-chain-from-11-stale"
        val db = helper.createDatabase(name, 11)
        seedCoreTables(db)
        seedVersionedTables(db, 11)
        db.close()
        helper.runMigrationsAndValidate(name, 20, true, *migrationsFrom(11))

        val room = Room.databaseBuilder(context, ReadAloudDatabase::class.java, name)
            .addMigrations(*allMigrations().toTypedArray()).build()
        try {
            val chapters = room.chapterDao().getVisibleChapters("b1", "LIBRIVOX")
            assertEquals("the seeded chapter is visible after the migration", 1, chapters.size)
            assertTrue("unmarked rows are never stale", !chapters.first().isStale)
        } finally {
            room.close()
        }
    }

    @Test
    fun fromVersion15KeepsImportedHoldingsWithNoOverrides() = runBlocking {
        val name = "migration-library-15-16"
        helper.createDatabase(name, 15).use { db ->
            db.execSQL("INSERT INTO library_import_batches VALUES (1, 'CSV', 0, 0)")
            db.execSQL(
                "INSERT INTO library_import_items VALUES (1, 'Personal', 'id:test', ?)",
                arrayOf<Any?>("""{"title":"A local book","status":"read","rating":4}"""),
            )
        }
        helper.runMigrationsAndValidate(name, 16, true, DatabaseModule.MIGRATION_15_16).close()
        val room = Room.databaseBuilder(context, ReadAloudDatabase::class.java, name)
            .addMigrations(*allMigrations().toTypedArray()).build()
        try {
            val book = org.readaloud.app.data.imports.LibraryImportRepository(room).holdings.first().single()
            assertEquals("A local book", book.book.title)
            assertEquals(4f, book.rating)
            assertEquals(org.readaloud.app.data.imports.LibraryReadingStatus.FINISHED, book.status)
            assertTrue(!book.hasRatingOverride)
        } finally {
            room.close()
        }
    }

    @Test
    fun fromVersion14KeepsExistingRowsAndStartsWithAnEmptyImportLibrary() = runBlocking {
        val database = migrateFrom(14)
        try {
            assertCoreDataSurvived(database)
            assertTrue(database.libraryImportDao().activeItems().isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun fromVersion13GainsTheDiscoveryTables() = runBlocking {
        // The 13 -> 14 step (discovery design sections 2/8): two ADDITIVE
        // tables. Migrated installs start with both empty, and the DAOs
        // round-trip on the migrated schema.
        val name = "migration-chain-from-13"
        val db = helper.createDatabase(name, 13)
        seedCoreTables(db, from = 13)
        seedVersionedTables(db, 13)
        db.close()
        helper.runMigrationsAndValidate(name, 20, true, *migrationsFrom(13))

        val room = Room.databaseBuilder(context, ReadAloudDatabase::class.java, name)
            .addMigrations(*allMigrations().toTypedArray())
            .build()
        try {
            // The feedback store round-trips (event semantics: undo-exactly-one).
            val feedbackDao = room.recommendationFeedbackDao()
            feedbackDao.insert(
                org.readaloud.app.data.local.db.entity.RecommendationFeedbackEventEntity(
                    id = "evt-1", targetKind = "CONNECTED_RECORDING", targetKey = "LIBRIVOX:b1",
                    reasonGroupId = "author:Herbert", recordedAt = 1000, legacyImport = false,
                ),
            )
            assertEquals(1, feedbackDao.all().size)
            feedbackDao.deleteById("evt-1")
            assertEquals(0, feedbackDao.all().size)

            // The observation cache round-trips with its expiry columns.
            val observationDao = room.providerObservationDao()
            observationDao.upsert(
                org.readaloud.app.data.local.db.entity.ProviderObservationEntity(
                    providerId = "AUDIBLE", market = "US", entityKind = "LISTING",
                    entityId = "B0001", payloadJson = "{}", observedAt = 1000,
                    expiresAt = 2000, matcherVersion = null,
                ),
            )
            assertEquals(1, observationDao.getFreshPartition("AUDIBLE", "US", "LISTING", 1500).size)
            assertEquals(0, observationDao.getFreshPartition("AUDIBLE", "US", "LISTING", 2500).size)
            assertCoreDataSurvived(room)
        } finally {
            room.close()
        }
    }

    @Test
    fun migratedSchemaServesThePreservationSave() = runBlocking {
        // End-to-end on a migrated v1 database: the F1 write paths (cache
        // re-write + chapter re-cache) work on the migrated schema and keep
        // user-owned data.
        val db = migrateFrom(1)
        try {
            val book = db.bookDao().getById("b1", "LIBRIVOX")!!
            db.bookDao().cacheMetadata(
                book.copy(title = "Old Book (2nd ed.)", cachedAt = 2000),
            )
            val reCached = db.bookDao().getById("b1", "LIBRIVOX")!!
            assertEquals("Old Book (2nd ed.)", reCached.title)
            assertTrue("bookmark survives the re-cache on a migrated row", reCached.isBookmarked)
            assertEquals(999L, reCached.lastPlayedAt)
            assertEquals(
                "the downloaded chapter survives the re-cache",
                1,
                db.chapterDao().getChapters("b1", "LIBRIVOX").size,
            )
        } finally {
            db.close()
        }
    }
}
