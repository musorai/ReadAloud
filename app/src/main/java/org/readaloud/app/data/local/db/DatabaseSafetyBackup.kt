// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.StatFs
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

class InsufficientDiskSpaceException(val requiredBytes: Long, val availableBytes: Long) :
    Exception("Safety copy requires $requiredBytes bytes; $availableBytes available")

class SafetyCopyException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Creates and verifies a recovery snapshot while the original is still closed. */
class DatabaseSafetyBackup(
    context: Context,
    private val rootDir: File = File(context.filesDir, "db_safety"),
    private val clock: () -> Long = System::currentTimeMillis,
    private val availableBytes: (File) -> Long = { StatFs(it.path).availableBytes },
    private val versionCode: Int = context.packageManager
        .getPackageInfo(context.packageName, 0).longVersionCode.toInt(),
) {
    private data class Inspection(val version: Int, val counts: Map<String, Long>?)

    /** Returns the verified directory, or null when no pre-upgrade copy is applicable. */
    fun ensureSafetyCopyBeforeOpen(databaseFile: File, targetVersion: Int): File? {
        if (!databaseFile.isFile) return null
        try {
            val source = inspectSource(databaseFile)
            if (source.version >= targetVersion) return null
            if (source.version < 1) {
                Log.w(TAG, "Skipping safety copy for invalid user_version ${source.version}")
                return null
            }
            val marker = marker(source.version, targetVersion)
            validReference(marker, databaseFile.name)?.let { return it }
            if (!rootDir.isDirectory && !rootDir.mkdirs()) {
                throw SafetyCopyException("Cannot create $rootDir")
            }
            val required = (databaseFile.length() * 1.5).toLong() +
                File("${databaseFile.path}-wal").length() + 16L * 1024 * 1024
            val available = availableBytes(databaseFile.parentFile)
            if (available < required) throw InsufficientDiskSpaceException(required, available)

            val temp = File(rootDir, ".tmp_${UUID.randomUUID()}")
            if (!temp.mkdirs()) throw SafetyCopyException("Cannot create $temp")
            var renamed = false
            try {
                listOf(databaseFile, databaseFile.sidecar("wal"), databaseFile.sidecar("shm"))
                    .filter(File::isFile)
                    .forEach { it.copyTo(File(temp, it.name)) }
                val expected = source.counts ?: inspectSource(databaseFile).counts
                    ?: throw SafetyCopyException("Cannot count source tables")
                val tempDb = File(temp, databaseFile.name)
                open(tempDb, false).use { db ->
                    db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use {
                        if (!it.moveToFirst() || it.getInt(0) != 0) {
                            throw SafetyCopyException("Safety copy checkpoint was busy")
                        }
                    }
                }
                verify(tempDb, source.version, expected)
                tempDb.sidecar("wal").delete()
                tempDb.sidecar("shm").delete()
                File(temp, ".done").writeText("${source.version}\n$targetVersion\n$versionCode\n")
                val finalDir = File(rootDir, "pre_v${source.version}_to_v${targetVersion}_${clock()}")
                if (!temp.renameTo(finalDir)) throw SafetyCopyException("Cannot atomically rename $temp")
                renamed = true
                marker.writeText(finalDir.name)
                pruneVerifiedCopies()
                return finalDir
            } finally {
                if (!renamed) temp.deleteRecursively()
            }
        } catch (e: InsufficientDiskSpaceException) {
            throw e
        } catch (e: SafetyCopyException) {
            throw e
        } catch (e: Exception) {
            throw SafetyCopyException("Could not create safety copy for ${databaseFile.name}", e)
        }
    }

    private fun marker(old: Int, target: Int) = File(rootDir, ".copied_${old}_to_${target}_v$versionCode")

    private fun validReference(marker: File, databaseName: String): File? {
        if (!marker.isFile) return null
        val reference = marker.readText().trim()
        val directory = File(rootDir, reference)
        val db = File(directory, databaseName)
        val valid = reference.isNotEmpty() && File(reference).name == reference &&
            directory.parentFile == rootDir && db.isFile && db.length() > 0 &&
            File(directory, ".done").isFile
        if (!valid) marker.delete()
        return directory.takeIf { valid }
    }

    private fun inspectSource(file: File): Inspection = try {
        open(file, true).use { Inspection(it.version, tableCounts(it)) }
    } catch (e: SQLiteException) {
        if (e.message?.contains("lock", true) != true && e.message?.contains("busy", true) != true) throw e
        Thread.sleep(200)
        val version = RandomAccessFile(file, "r").use { it.seek(60); it.readInt() }
        Inspection(version, null)
    }

    private fun open(file: File, readOnly: Boolean): SQLiteDatabase = SQLiteDatabase.openDatabase(
        file.path, null,
        SQLiteDatabase.NO_LOCALIZED_COLLATORS or if (readOnly) SQLiteDatabase.OPEN_READONLY else 0,
    )

    private fun verify(file: File, oldVersion: Int, expected: Map<String, Long>) {
        open(file, true).use { db ->
            var integrityRows = 0
            db.rawQuery("PRAGMA integrity_check", null).use {
                while (it.moveToNext()) {
                    integrityRows++
                    if (!it.getString(0).equals("ok", true)) {
                        throw SafetyCopyException("Safety copy integrity_check failed")
                    }
                }
            }
            if (integrityRows == 0 || db.version != oldVersion || tableCounts(db) != expected) {
                throw SafetyCopyException("Safety copy version or table row counts differ")
            }
        }
    }

    private fun tableCounts(db: SQLiteDatabase): Map<String, Long> {
        val tables = db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
                "AND name NOT IN ('android_metadata','room_master_table') ORDER BY name", null,
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        return tables.associateWith { table ->
            val quoted = "\"${table.replace("\"", "\"\"")}\""
            db.rawQuery("SELECT COUNT(*) FROM $quoted", null).use {
                it.moveToFirst()
                it.getLong(0)
            }
        }
    }

    private fun pruneVerifiedCopies() {
        rootDir.listFiles().orEmpty().filter { it.isDirectory && File(it, ".done").isFile }
            .sortedByDescending { it.name.substringAfterLast('_').toLongOrNull() ?: it.lastModified() }
            .drop(2).forEach(File::deleteRecursively)
    }

    private fun File.sidecar(suffix: String) = File("$path-$suffix")

    private companion object { const val TAG = "DatabaseSafetyBackup" }
}
