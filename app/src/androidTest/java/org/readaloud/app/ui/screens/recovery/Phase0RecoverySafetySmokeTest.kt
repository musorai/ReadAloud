// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.recovery

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.BuildConfig
import org.readaloud.app.R
import org.readaloud.app.data.local.db.DatabaseOpenRecoveryException
import org.readaloud.app.data.local.db.DatabaseSafetyBackup

@RunWith(AndroidJUnit4::class)
@MediumTest
class Phase0RecoverySafetySmokeTest {
    @get:Rule val composeRule = createComposeRule()
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val names = listOf("phase0-recovery-failed.db", "phase0-recovery-restore.db")
    private val safetyRoot get() = File(context.filesDir, "db_safety")

    @Before @After fun cleanFixtures() {
        names.forEach { name ->
            val db = context.getDatabasePath(name)
            listOf(db, File("${db.path}-wal"), File("${db.path}-shm"), File("${db.path}-restore.tmp"))
                .forEach(File::delete)
        }
        safetyRoot.listFiles().orEmpty().filter { dir ->
            dir.isDirectory && names.any { File(dir, it).isFile }
        }.forEach(File::deleteRecursively)
        listOf("exports", "external_open").forEach { File(context.cacheDir, it).deleteRecursively() }
    }

    private fun launch(
        db: File,
        copy: File?,
        required: Long = 0,
        available: Long = 0,
    ): ActivityScenario<SafeModeRecoveryActivity> = ActivityScenario.launch(
        SafeModeRecoveryActivity.createIntent(
            context,
            DatabaseOpenRecoveryException(db, copy, IllegalStateException("injected open failure")),
            requiredBytes = required,
            availableBytes = available,
        ),
    )

    @Test fun failedOpenShowsRecoveryWithoutOpeningDatabaseAgain() {
        val db = context.getDatabasePath(names[0]).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val original = db.readBytes()
        launch(db, null, required = Long.MAX_VALUE, available = 0).use {
            composeRule.onNodeWithTag("recovery.screen").assertExists()
            assertFalse(
                context.packageManager.getActivityInfo(
                    ComponentName(context, SafeModeRecoveryActivity::class.java), 0,
                ).exported,
            )
            composeRule.onNodeWithTag("recovery.lowStorage").assertExists()
            composeRule.onNodeWithTag("recovery.restore").assertIsNotEnabled()
            composeRule.onNodeWithTag("recovery.reset").assertIsNotEnabled()
            composeRule.onNodeWithTag("recovery.export").assertIsEnabled()
            assertArrayEquals("recovery must not reopen or alter the failed DB", original, db.readBytes())
            composeRule.onNodeWithTag("recovery.retry").performClick()
            composeRule.waitForIdle()
            assertArrayEquals(original, db.readBytes())
            composeRule.onNodeWithTag("recovery.restore").assertIsNotEnabled()
        }
    }

    @Test fun restoreExportRetryPreserveFailedFilesAndBlockUnsafeReset() {
        val db = context.getDatabasePath(names[1])
        db.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(db, null).use {
            it.execSQL("CREATE TABLE sample(value TEXT NOT NULL)")
            it.execSQL("INSERT INTO sample VALUES ('before')")
            it.version = 19
        }
        val copy = requireNotNull(
            DatabaseSafetyBackup(context, availableBytes = { Long.MAX_VALUE })
                .ensureSafetyCopyBeforeOpen(db, 20),
        )
        SQLiteDatabase.openOrCreateDatabase(db, null).use {
            it.execSQL("UPDATE sample SET value='failed'")
        }
        val failedWal = File("${db.path}-wal").apply { writeText("failed-wal") }
        launch(db, copy).use {
            composeRule.waitUntil(5_000) {
                runCatching { composeRule.onNodeWithTag("recovery.verified").assertExists() }.isSuccess
            }
            composeRule.onNodeWithTag("recovery.retry").performClick()
            composeRule.onNodeWithTag("recovery.verified").assertExists()
            composeRule.onNodeWithTag("recovery.reset").assertIsEnabled()

            val target = File(context.cacheDir, "exports/exported.db").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(0))
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
            it.onActivity { activity -> assertTrue(activity.exportSnapshot(uri)) }
            assertArrayEquals(File(copy, db.name).readBytes(), target.readBytes())

            composeRule.onNodeWithTag("recovery.restore").performClick()
            composeRule.waitUntil(5_000) {
                runCatching { composeRule.onNodeWithTag("recovery.restart").assertExists() }.isSuccess
            }
        }
        SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY).use { restored ->
            assertEquals(19, restored.version)
            restored.rawQuery("SELECT value FROM sample", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("before", it.getString(0))
            }
        }
        val failedDir = requireNotNull(
            safetyRoot.listFiles().orEmpty().singleOrNull {
                it.name.startsWith("failed_") && File(it, db.name).isFile
            },
        )
        SQLiteDatabase.openDatabase(File(failedDir, db.name).path, null, SQLiteDatabase.OPEN_READONLY).use {
            it.rawQuery("SELECT value FROM sample", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("failed", cursor.getString(0))
            }
        }
        assertEquals("failed-wal", File(failedDir, failedWal.name).readText())
    }

    @Test fun allThreeBlocksExcludeSecretsArtifactsAndNoIncludes() {
        val expected = setOf(
            "downloads/", "copy-staging/", "datastore/secrets.preferences_pb",
            "datastore/secrets.preferences_pb.tmp", "textbooks/", "library_imports/",
            "reader_cache/", "tts_cache/", "stream_cache/", "cues/", "db_safety/",
            "asr_index/", "asr_models/",
        )
        assertEquals(expected, exclusions(R.xml.full_backup_content, "full-backup-content"))
        assertEquals(expected, exclusions(R.xml.data_extraction_rules, "cloud-backup"))
        assertEquals(expected, exclusions(R.xml.data_extraction_rules, "device-transfer"))
        assertEquals(
            setOf("exports" to "exports/", "external_open" to "external_open/"),
            fileProviderPaths(),
        )

        val exported = File(context.cacheDir, "exports/test.md").apply {
            parentFile?.mkdirs()
            writeText("harmless")
            setLastModified(System.currentTimeMillis() - 25L * 60 * 60 * 1000)
        }
        val authority = "${context.packageName}.fileprovider"
        val provider = context.packageManager.getProviderInfo(
            ComponentName(context, FileProvider::class.java), PackageManager.GET_META_DATA,
        )
        assertFalse(provider.exported)
        assertTrue(provider.grantUriPermissions)
        assertEquals(R.xml.file_paths, provider.metaData.getInt("android.support.FILE_PROVIDER_PATHS"))
        val uri = FileProvider.getUriForFile(context, authority, exported)
        assertEquals("content", uri.scheme)
        assertEquals(authority, uri.authority)
        if (BuildConfig.APPLICATION_ID.endsWith(".debug")) {
            assertNotEquals("org.readaloud.app.fileprovider", uri.authority)
        }
        assertTrue(exported.isFile)
        assertEquals("harmless", context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText())
        val share = Intent(Intent.ACTION_SEND, uri).apply {
            clipData = ClipData.newRawUri("export", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        assertEquals(uri, share.clipData?.getItemAt(0)?.uri)
        assertTrue(share.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertThrows(IllegalArgumentException::class.java) {
            FileProvider.getUriForFile(context, authority, File(context.cacheDir, "outside.md"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FileProvider.getUriForFile(context, authority, File(exported.parentFile, "../outside.md"))
        }
        val external = File(context.cacheDir, "external_open/book.epub").apply {
            parentFile?.mkdirs()
            writeText("epub")
        }
        assertEquals("content", FileProvider.getUriForFile(context, authority, external).scheme)
        assertFalse(FileProvider.getUriForFile(context, authority, external).toString().startsWith("file:"))
    }

    private fun exclusions(resource: Int, section: String): Set<String> {
        val parser = context.resources.getXml(resource)
        var active = false
        val result = mutableSetOf<String>()
        parser.use {
            while (it.eventType != android.content.res.XmlResourceParser.END_DOCUMENT) {
                if (it.eventType == android.content.res.XmlResourceParser.START_TAG) {
                    if (it.name == section) active = true
                    assertFalse("include re-exposes private roots", it.name == "include")
                    if (active && it.name == "exclude") {
                        assertEquals("file", it.getAttributeValue(null, "domain"))
                        result += requireNotNull(it.getAttributeValue(null, "path"))
                    }
                } else if (it.eventType == android.content.res.XmlResourceParser.END_TAG && it.name == section) {
                    active = false
                }
                it.next()
            }
        }
        return result
    }

    private fun fileProviderPaths(): Set<Pair<String, String>> {
        val result = mutableSetOf<Pair<String, String>>()
        context.resources.getXml(R.xml.file_paths).use {
            while (it.eventType != android.content.res.XmlResourceParser.END_DOCUMENT) {
                if (it.eventType == android.content.res.XmlResourceParser.START_TAG && it.name != "paths") {
                    assertEquals("cache-path", it.name)
                    result += requireNotNull(it.getAttributeValue(null, "name")) to
                        requireNotNull(it.getAttributeValue(null, "path"))
                }
                it.next()
            }
        }
        return result
    }
}
