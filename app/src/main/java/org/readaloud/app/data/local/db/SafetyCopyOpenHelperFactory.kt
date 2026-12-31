// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

import android.content.Context
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.readaloud.app.R

class DatabaseOpenRecoveryException(
    val databaseFile: File,
    val safetyCopy: File?,
    cause: Throwable,
) : Exception("Database open failed; original files were retained", cause)

/** Runs the safety-copy gate before either readable or writable delegate open. */
class SafetyCopyOpenHelperFactory(
    private val context: Context,
    private val targetVersion: Int,
    private val backup: DatabaseSafetyBackup = DatabaseSafetyBackup(context),
    private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory(),
    private val onWarning: (Int) -> Unit = {
        Log.w(TAG, context.getString(it))
    },
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val name = configuration.name ?: return delegate.create(configuration)
        return CopyingOpenHelper(delegate.create(configuration), context.getDatabasePath(name))
    }

    private inner class CopyingOpenHelper(
        private val wrapped: SupportSQLiteOpenHelper,
        private val databaseFile: File,
    ) : SupportSQLiteOpenHelper {
        private var prepared = false
        private var safetyCopy: File? = null
        private val lock = locks.computeIfAbsent(databaseFile.absolutePath) { Any() }

        override val databaseName: String? get() = wrapped.databaseName
        override val readableDatabase: SupportSQLiteDatabase get() = open { wrapped.readableDatabase }
        override val writableDatabase: SupportSQLiteDatabase get() = open { wrapped.writableDatabase }

        private fun <T> open(block: () -> T): T = synchronized(lock) {
            if (!prepared) {
                try {
                    safetyCopy = backup.ensureSafetyCopyBeforeOpen(databaseFile, targetVersion)
                } catch (_: InsufficientDiskSpaceException) {
                    onWarning(R.string.ux_not_enough_free_space_recovery_copy)
                }
                prepared = true
            }
            try {
                return block()
            } catch (e: Exception) {
                try {
                    wrapped.close()
                } catch (close: Exception) {
                    e.addSuppressed(close)
                }
                throw DatabaseOpenRecoveryException(databaseFile, safetyCopy, e)
            }
        }

        override fun close() = wrapped.close()
        override fun setWriteAheadLoggingEnabled(enabled: Boolean) =
            wrapped.setWriteAheadLoggingEnabled(enabled)
    }

    private companion object {
        const val TAG = "SafetyCopyOpenHelper"
        val locks = ConcurrentHashMap<String, Any>()
    }
}
