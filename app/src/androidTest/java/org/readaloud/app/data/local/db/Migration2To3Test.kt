package org.readaloud.app.data.local.db

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.MediumTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.di.DatabaseModule
import org.readaloud.app.domain.model.NarrationType

/**
 * Migration safety (plan Task 10.3 / risk 11, extended for Phases 12-13): a v1
 * database (real installs may still be at v1) is created, seeded with user data,
 * then migrated through the full 1->2->3->4->5->6->7->8 path. Asserts bookmarks and
 * playback positions survive, server_copies (created by 1->2) is present, the
 * Phase 10 discovery columns are readable and writable, the Phase 12 follows /
 * saved_searches tables exist, and the Phase 13 series / series_books /
 * work_states tables exist, and the Phase 13 books.series_id column
 * exists, the Phase 15 update_events table exists, and the Phase 16
 * enrichment table exists, and the U6 tracked_works table exists.
 * runMigrationsAndValidate checks the post-migration schema against the
 * exported 9.json, so any migration/entity mismatch fails here rather than
 * at runtime.
 */
@RunWith(AndroidJUnit4::class)
@MediumTest
class Migration2To3Test {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var helper: MigrationTestHelper

    @Before
    fun setup() {
        helper = MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            ReadAloudDatabase::class.java,
        )
    }

    @Test
    fun migration1to2to3PreservesUserData() = runBlocking {
        // 1. Create a v1 database and seed user data with the v1 columns only.
        val dbV1 = helper.createDatabase(TEST_DB, 1)
        dbV1.execSQL(
            "INSERT INTO books (id, source, title, author, genre, description, cover_url, " +
                "duration_ms, source_url, is_bookmarked, is_pinned, last_played_at, cached_at) " +
                "VALUES ('b1', 'LIBRIVOX', 'Old Book', 'Author A', 'Drama', 'desc', 'cover', " +
                "1000, 'src', 1, 0, 999, 1000)",
        )
        dbV1.execSQL(
            "INSERT INTO playback_positions (book_id, book_source, chapter_id, position_ms, updated_at) " +
                "VALUES ('b1', 'LIBRIVOX', 'ch1', 5000, 12345)",
        )
        dbV1.close()

        // 2. Migrate v1 -> v9 (the full path; real installs may be at v1),
        //    validating against the exported 9.json (includes U6 tracked_works).
        helper.runMigrationsAndValidate(
            TEST_DB,
            9,
            true,
            DatabaseModule.MIGRATION_1_2,
            DatabaseModule.MIGRATION_2_3,
            DatabaseModule.MIGRATION_3_4,
            DatabaseModule.MIGRATION_4_5,
            DatabaseModule.MIGRATION_5_6,
            DatabaseModule.MIGRATION_6_7,
            DatabaseModule.MIGRATION_7_8,
            DatabaseModule.MIGRATION_8_9,
        )

        // 3. Open the migrated database and assert the data survived.
        val db = Room.databaseBuilder(context, ReadAloudDatabase::class.java, TEST_DB)
            .addMigrations(
                DatabaseModule.MIGRATION_1_2,
                DatabaseModule.MIGRATION_2_3,
                DatabaseModule.MIGRATION_3_4,
                DatabaseModule.MIGRATION_4_5,
                DatabaseModule.MIGRATION_5_6,
                DatabaseModule.MIGRATION_6_7,
                DatabaseModule.MIGRATION_7_8,
                DatabaseModule.MIGRATION_8_9,
            )
            .build()
        try {
            val book = db.bookDao().getById("b1", "LIBRIVOX")
            assertNotNull("bookmark row must survive the migration", book)
            assertEquals(true, book!!.isBookmarked)
            assertEquals("Old Book", book.title)
            assertEquals("Drama", book.genre)
            // New discovery columns read back as null/empty for a pre-migration row.
            assertNull(book.language)
            assertNull(book.narrator)
            assertNull(book.workKey)

            val position = db.playbackPositionDao().get("b1", "LIBRIVOX")
            assertNotNull("playback position must survive the migration", position)
            assertEquals(5000L, position!!.positionMs)

            // server_copies was created by 1->2 and must exist (query does not throw).
            assertNull(db.serverCopyDao().get("absent-key"))

            // 4. The new columns are writable and readable (round trip).
            val updated = book.copy(
                language = "de",
                languageNative = "German",
                narrator = "Markus Wachenheim",
                narrationType = NarrationType.HUMAN.name,
                genres = """["Drama","Science"]""",
                publishedYear = 1887,
                firstSeenAt = 1_700_000_000_000L,
            )
            db.bookDao().upsert(updated)
            val reloaded = db.bookDao().getById("b1", "LIBRIVOX")!!
            assertEquals("de", reloaded.language)
            assertEquals("German", reloaded.languageNative)
            assertEquals("Markus Wachenheim", reloaded.narrator)
            assertEquals(1887, reloaded.publishedYear)
            assertEquals(1_700_000_000_000L, reloaded.firstSeenAt)

            // U6: the tracked_works table exists and round-trips; a
            // pre-migration install starts with an empty table.
            assertNull(db.trackedWorkDao().get("OL1W"))
            db.trackedWorkDao().upsert(
                org.readaloud.app.data.local.db.entity.TrackedWorkEntity(
                    workKey = "OL1W",
                    title = "Dune",
                    author = "Herbert",
                    provider = "openlibrary",
                    trackedAt = 1_700_000_000_000L,
                    lastCheckedAt = null,
                ),
            )
            val tracked = db.trackedWorkDao().get("OL1W")
            assertNotNull("tracked_works must survive the migration", tracked)
            assertEquals("Dune", tracked!!.title)
        } finally {
            db.close()
        }
    }

    private companion object {
        const val TEST_DB = "migration-2-to-3-test-db"
    }
}