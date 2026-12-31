// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.recovery

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.readaloud.app.R
import org.readaloud.app.data.local.db.DatabaseOpenRecoveryException
import org.readaloud.app.data.local.db.DatabaseSafetyBackup
import org.readaloud.app.data.local.db.InsufficientDiskSpaceException
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.ui.theme.ReadAloudTheme

/** Standalone, Hilt-free recovery UI: constructing it never constructs or opens Room. */
class SafeModeRecoveryActivity : ComponentActivity() {
    internal data class UiState(
        val database: File? = null,
        val candidate: File? = null,
        val verified: File? = null,
        val requiredBytes: Long = 0,
        val availableBytes: Long = 0,
        val restored: Boolean = false,
    )

    private val state = mutableStateOf(UiState())
    private val operationLock = Any()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        state.value = UiState(
            database = intent.getStringExtra(EXTRA_DATABASE)?.let(::File)
                ?: getDatabasePath(ReadAloudDatabase.NAME),
            candidate = intent.getStringExtra(EXTRA_COPY)?.let(::File),
            requiredBytes = intent.getLongExtra(EXTRA_REQUIRED, 0),
            availableBytes = intent.getLongExtra(EXTRA_AVAILABLE, 0),
        )
        setContent {
            ReadAloudTheme {
                RecoveryScreen(
                    state = state.value,
                    onRetry = ::retry,
                    onRestore = ::restore,
                    onExport = ::exportSnapshot,
                    onRestart = ::restart,
                )
            }
        }
        refresh()
    }

    private fun refresh() {
        val current = state.value
        lifecycleScope.launch {
            val verified = withContext(Dispatchers.IO) { validateCopy(current.candidate, current.database) }
            state.value = state.value.copy(verified = verified)
        }
    }

    private fun retry() {
        val current = state.value
        val database = current.database ?: return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                synchronized(operationLock) {
                    try {
                        if (current.candidate == null && !hasSqliteHeader(database)) {
                            return@synchronized current.copy(verified = null)
                        }
                        val copy = DatabaseSafetyBackup(this@SafeModeRecoveryActivity)
                            .ensureSafetyCopyBeforeOpen(database, 20) ?: current.candidate
                        current.copy(candidate = copy, verified = validateCopy(copy, database))
                    } catch (e: InsufficientDiskSpaceException) {
                        current.copy(
                            verified = null,
                            requiredBytes = e.requiredBytes,
                            availableBytes = e.availableBytes,
                        )
                    } catch (_: Exception) {
                        current.copy(verified = null)
                    }
                }
            }
            state.value = result
        }
    }

    /** Writes the verified snapshot, or the retained failed DB when no snapshot exists, to user-chosen SAF. */
    fun exportSnapshot(destination: Uri): Boolean {
        val current = state.value
        val source = current.verified?.let { File(it, current.database?.name.orEmpty()) }
            ?: current.database?.takeIf(File::isFile)
            ?: return false
        return try {
            contentResolver.openOutputStream(destination, "w")?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: return false
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun restore() {
        lifecycleScope.launch {
            val restored = withContext(Dispatchers.IO) {
                synchronized(operationLock) { restoreVerified(state.value) }
            }
            if (restored) state.value = state.value.copy(restored = true)
        }
    }

    private fun restoreVerified(current: UiState): Boolean {
        val database = current.database ?: return false
        val copy = validateCopy(current.candidate, database) ?: return false
        val snapshot = File(copy, database.name)
        val root = File(filesDir, "db_safety")
        val failed = File(root, "failed_${System.currentTimeMillis()}")
        if (!failed.mkdirs()) return false
        val originals = listOf(database, File("${database.path}-wal"), File("${database.path}-shm"))
        originals.filter(File::isFile).forEach { source ->
            if (!source.renameTo(File(failed, source.name))) return false
        }
        val temp = File(database.parentFile, ".${database.name}.restore_${UUID.randomUUID()}.tmp")
        return try {
            snapshot.inputStream().use { input ->
                temp.outputStream().use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            if (!temp.renameTo(database)) throw IOException("Could not install verified recovery copy")
            true
        } catch (_: Exception) {
            temp.delete()
            false
        }
    }

    private fun restart() {
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            startActivity(it)
        }
        finishAffinity()
    }

    private fun hasSqliteHeader(file: File): Boolean {
        if (!file.isFile || file.length() < 16) return false
        return try {
            val header = ByteArray(16)
            file.inputStream().use { if (it.read(header) != header.size) return false }
            header.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII))
        } catch (_: Exception) {
            false
        }
    }

    private fun validateCopy(copy: File?, database: File?): File? {
        if (copy == null || database == null) return null
        val root = File(filesDir, "db_safety").canonicalFile
        val directory = copy.canonicalFile
        val snapshot = File(directory, database.name)
        val marker = File(directory, ".done")
        if (directory.parentFile != root || !directory.name.startsWith("pre_v") ||
            !snapshot.isFile || snapshot.length() == 0L || !marker.isFile ||
            marker.readLines().getOrNull(1)?.toIntOrNull() != 20
        ) return null
        return try {
            SQLiteDatabase.openDatabase(
                snapshot.path, null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { db ->
                var rows = 0
                db.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        rows++
                        if (!cursor.getString(0).equals("ok", true)) return null
                    }
                }
                directory.takeIf { rows > 0 }
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val EXTRA_DATABASE = "database"
        private const val EXTRA_COPY = "copy"
        private const val EXTRA_REQUIRED = "required"
        private const val EXTRA_AVAILABLE = "available"

        fun createIntent(
            context: Context,
            failure: DatabaseOpenRecoveryException,
            requiredBytes: Long = 0,
            availableBytes: Long = 0,
        ) = Intent(context, SafeModeRecoveryActivity::class.java)
            .putExtra(EXTRA_DATABASE, failure.databaseFile.absolutePath)
            .putExtra(EXTRA_COPY, failure.safetyCopy?.absolutePath)
            .putExtra(EXTRA_REQUIRED, requiredBytes)
            .putExtra(EXTRA_AVAILABLE, availableBytes)
    }
}

@Composable
private fun RecoveryScreen(
    state: SafeModeRecoveryActivity.UiState,
    onRetry: () -> Unit,
    onRestore: () -> Unit,
    onExport: (Uri) -> Boolean,
    onRestart: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val create = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) { onExport(uri) }
    }
    val verified = state.verified != null
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)
            .testTag("recovery.screen"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.ui_safe_mode), style = MaterialTheme.typography.headlineSmall)
        if (verified) {
            Text(stringResource(R.string.uix_safety_copy_ok), Modifier.testTag("recovery.verified"))
        } else {
            Text(
                stringResource(
                    if (state.requiredBytes > state.availableBytes) {
                        R.string.ux_not_enough_free_space_recovery_copy
                    } else {
                        R.string.ux_retry_safety_copy
                    },
                ),
                Modifier.testTag("recovery.lowStorage"),
            )
            Text(stringResource(R.string.uix_reset_blocked))
        }
        OutlinedButton(onClick = onRetry, modifier = Modifier.testTag("recovery.retry")) {
            Text(stringResource(R.string.ux_retry_safety_copy))
        }
        Button(
            onClick = { create.launch("ReadAloud-recovery.db") },
            enabled = verified || state.database?.isFile == true,
            modifier = Modifier.testTag("recovery.export"),
        ) { Text(stringResource(R.string.backup_export)) }
        Button(
            onClick = onRestore,
            enabled = verified && !state.restored,
            modifier = Modifier.testTag("recovery.restore"),
        ) { Text(stringResource(R.string.uix7_restore_safety_copy)) }
        OutlinedButton(
            onClick = onRestore,
            enabled = verified && !state.restored,
            modifier = Modifier.testTag("recovery.reset"),
        ) {
            Text(stringResource(if (verified) R.string.uix7_restore_safety_copy else R.string.uix_reset_blocked))
        }
        if (state.restored) {
            Button(onClick = onRestart, modifier = Modifier.testTag("recovery.restart")) {
                Text(stringResource(R.string.home_retry))
            }
        }
    }
}
