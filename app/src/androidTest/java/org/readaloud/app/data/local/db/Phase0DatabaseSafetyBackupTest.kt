// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.R

@RunWith(AndroidJUnit4::class)
@MediumTest
class Phase0DatabaseSafetyBackupTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var migrations: MigrationTestHelper
    private val names = mutableListOf<String>()
    private val roots = mutableListOf<File>()

    @Before fun setUp() {
        migrations = MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(), ReadAloudDatabase::class.java,
        )
    }

    @After fun tearDown() {
        names.forEach(context::deleteDatabase)
        roots.forEach(File::deleteRecursively)
    }

    private fun quote(value: String) = "\"${value.replace("\"", "\"\"")}\""

    private fun tables(db: SupportSQLiteDatabase): List<String> = db.query(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
            "AND name NOT IN ('android_metadata','room_master_table') ORDER BY name",
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

    private fun seed19(name: String): Map<String, Long> {
        names += name
        val db = migrations.createDatabase(name, 19)
        tables(db).forEach { table ->
            val columns = db.query("PRAGMA table_info(${quote(table)})").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(1) to cursor.getString(2)) }
            }
            val values = columns.joinToString(",") { (_, type) ->
                when {
                    type.contains("INT", true) -> "1"
                    type.contains("REAL", true) || type.contains("FLOA", true) -> "1.0"
                    type.contains("BLOB", true) -> "X'01'"
                    else -> "'row'"
                }
            }
            db.execSQL("INSERT INTO ${quote(table)} VALUES ($values)")
        }
        val result = tables(db).associateWith { 1L }
        assertEquals(23, result.size)
        db.close()
        return result
    }

    private fun backup(name: String, freeBytes: Long = Long.MAX_VALUE): DatabaseSafetyBackup {
        val root = File(context.cacheDir, "$name-safety").apply(File::deleteRecursively)
        roots += root
        return DatabaseSafetyBackup(
            context, rootDir = root, clock = { 1_700_000_000_000L },
            availableBytes = { freeBytes }, versionCode = 41,
        )
    }

    private fun openHelper(
        name: String,
        backup: DatabaseSafetyBackup,
        onWarning: (Int) -> Unit = {},
        onUpgrade: (SupportSQLiteDatabase) -> Unit = {},
    ): SupportSQLiteOpenHelper {
        val callback = object : SupportSQLiteOpenHelper.Callback(20) {
            override fun onCreate(db: SupportSQLiteDatabase) = Unit
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                onUpgrade(db)
        }
        return SafetyCopyOpenHelperFactory(context, 20, backup, onWarning = onWarning).create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(callback).build(),
        )
    }

    private fun inspect(file: File): Pair<Int, Map<String, Long>> {
        SQLiteDatabase.openDatabase(
            file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        ).use { db ->
            val tables = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
                    "AND name NOT IN ('android_metadata','room_master_table') ORDER BY name", null,
            ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            val counts = tables.associateWith { table ->
                db.rawQuery("SELECT COUNT(*) FROM ${quote(table)}", null).use {
                    it.moveToFirst(); it.getLong(0)
                }
            }
            return db.version to counts
        }
    }

    @Test fun copyExistsBeforeThrowingMigrationAndRestoresAllRows() {
        val name = "phase0-throwing-migration"
        val expected = seed19(name)
        val backup = backup(name)
        var copyBeforeMigration: File? = null
        val helper = openHelper(name, backup, onUpgrade = {
            copyBeforeMigration = File(context.cacheDir, "$name-safety").listFiles()
                ?.firstOrNull { it.isDirectory && File(it, ".done").isFile }
            error("injected migration failure")
        })
        val failure = assertThrows(DatabaseOpenRecoveryException::class.java) { helper.writableDatabase }
        assertNotNull(copyBeforeMigration)
        val copy = requireNotNull(failure.safetyCopy)
        assertEquals(copyBeforeMigration, copy)
        assertTrue(File(copy, ".done").isFile)
        assertEquals(19 to expected, inspect(File(copy, name)))
        assertEquals("failed original remains intact", 19 to expected, inspect(context.getDatabasePath(name)))

        val restoredName = "$name-restored"
        names += restoredName
        File(copy, name).copyTo(context.getDatabasePath(restoredName), overwrite = true)
        assertEquals("all 23 tables restore", 19 to expected, inspect(context.getDatabasePath(restoredName)))

        File(copy, name).writeBytes(ByteArray(0))
        val refreshed = requireNotNull(
            DatabaseSafetyBackup(
                context, rootDir = File(context.cacheDir, "$name-safety"),
                clock = { 1_700_000_000_001L }, availableBytes = { Long.MAX_VALUE }, versionCode = 41,
            ).ensureSafetyCopyBeforeOpen(context.getDatabasePath(name), 20),
        )
        assertTrue("zero-byte referenced copy must not be reused", refreshed != copy)
        assertTrue(File(refreshed, name).length() > 0)
        assertEquals(19 to expected, inspect(File(refreshed, name)))
        assertEquals(
            refreshed.name,
            File(File(context.cacheDir, "$name-safety"), ".copied_19_to_20_v41").readText().trim(),
        )
    }

    @Test fun readableAndWritableOpenShareOneVerifiedCopy() {
        val name = "phase0-shared-open"
        seed19(name)
        val helper = openHelper(name, backup(name))
        helper.readableDatabase
        helper.writableDatabase.close()
        val copies = File(context.cacheDir, "$name-safety").listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("pre_v19_to_v20_") }.orEmpty()
        assertEquals(1, copies.size)
        assertTrue(File(copies.single(), ".done").isFile)
        assertTrue(File(File(context.cacheDir, "$name-safety"), ".copied_19_to_20_v41").isFile)
    }

    @Test fun lowDiskAndForeignVersionPreserveOriginalFiles() {
        val lowDisk = "phase0-low-disk"
        val expected = seed19(lowDisk)
        var warning: Int? = null
        val helper = openHelper(lowDisk, backup(lowDisk, freeBytes = 0), onWarning = { warning = it })
        helper.writableDatabase.close()
        assertEquals(R.string.ux_not_enough_free_space_recovery_copy, warning)
        assertEquals(20 to expected, inspect(context.getDatabasePath(lowDisk)))
        assertTrue(File(context.cacheDir, "$lowDisk-safety").listFiles().orEmpty().none { it.isDirectory })

        val foreign = "phase0-foreign-version"
        seed19(foreign)
        SQLiteDatabase.openDatabase(context.getDatabasePath(foreign).path, null, 0).use { it.version = 999 }
        val before = inspect(context.getDatabasePath(foreign))
        val foreignHelper = openHelper(foreign, backup(foreign))
        assertThrows(DatabaseOpenRecoveryException::class.java) { foreignHelper.writableDatabase }
        assertEquals(before, inspect(context.getDatabasePath(foreign)))
        assertNull(File(context.cacheDir, "$foreign-safety").listFiles()
            ?.firstOrNull { it.isDirectory && it.name.startsWith("pre_") })
    }
}
