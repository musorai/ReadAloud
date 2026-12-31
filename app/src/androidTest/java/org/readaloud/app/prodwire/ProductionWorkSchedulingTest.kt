// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.prodwire

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.updates.UpdatesScanWorker

/**
 * D01.3 production-wired foundation, part 3 of 3: real persistent scheduling.
 *
 * The `ReadAloudApplication.onCreate` of the REAL app has already scheduled
 * the periodic updates scan through the production on-demand WorkManager
 * (no `WorkManagerTestInitHelper`, no synchronous executor, no in-memory
 * queue). This test verifies what Application startup actually produced, at
 * three levels:
 *
 *  - WorkManager API: exactly ONE unique periodic scan; its state is a live
 *    scheduled state (ENQUEUED - RUNNING is accepted on devices whose timer
 *    fires the first period early; a finished state would mean the scan
 *    already ran, impossible inside the 12-hour period); the app's real
 *    CONNECTED constraint; the tag set is exactly the library's DEFAULT
 *    worker-class tag - WorkRequest.Builder (2.12.0, verified in the pinned
 *    bytecode) seeds its tags with `workerClass.getName()`, and
 *    schedulePeriodic adds nothing beyond it.
 *  - The real file: the WorkManager WorkDatabase exists on disk -
 *    `no_backup/androidx.work.workdb` (the library's default location,
 *    device-verified on API 29 and 35 via read-only `run-as find`, with
 *    `-wal`/`-shm` journals). The ProdWiredRunner fixture wipe covers
 *    `no_backup`, so the fresh-fixture boundary includes the work database.
 *  - The persisted record: the WorkSpec row joined through `WorkName` by the
 *    unique name carries the ACTUAL worker class
 *    (`org.readaloud.app.data.updates.UpdatesScanWorker`) and the 12-hour
 *    interval, and its row id IS the WorkInfo id above.
 *  - KEEP identity: re-scheduling through the app's own production entry
 *    point ([UpdatesScanWorker.schedulePeriodic], the policy every app start
 *    takes) keeps the SAME work id and the SAME single row - no duplicate
 *    job, no delete-and-recreate.
 *
 * The unique-name constant mirrors the private `UpdatesScanWorker.UNIQUE_NAME`;
 * the WorkSpec/WorkName table and column names are androidx.work 2.12.0's
 * schema (WorkSpec: id, worker_class_name, interval_duration; WorkName: name,
 * work_spec_id). Any drift fails loudly below instead of passing silently.
 *
 * Scope honesty: this proves the scheduling records of a running process.
 * Cross-process persistence (kill the PID, relaunch, find the same work) and
 * ordinary worker recovery are the separate D01.3 slices and are NOT claimed
 * here.
 */
@RunWith(AndroidJUnit4::class)
@ProductionWired
class ProductionWorkSchedulingTest {

    companion object {
        /** Mirrors the private `UpdatesScanWorker.UNIQUE_NAME`. */
        private const val UNIQUE_SCAN_NAME = "updates-periodic-scan"

        /** The WorkManager WorkDatabase file name (library default). */
        private const val WORK_DATABASE_NAME = "androidx.work.workdb"

        private val TWELVE_HOURS_MS = TimeUnit.HOURS.toMillis(12)
    }

    @Before
    fun requireProductionApplication() {
        ProdwiredGraph.requireProductionApplication()
    }

    @Test
    fun appStartSchedulesTheRealScanOnceOnTheRealPersistentWorkManager() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // The real on-demand WorkManager (Configuration.Provider on the real
        // application) - resolves without any test init helper.
        val workManager = WorkManager.getInstance(context)

        val scheduled = scheduledScan(workManager)
        assertEquals(
            "Application startup must schedule exactly one periodic scan",
            1,
            scheduled.size,
        )
        val info = scheduled[0]
        assertFalse(
            "The scan must still be scheduled (a finished state would mean it " +
                "already ran, impossible inside its 12-hour period): ${info.state}",
            info.state.isFinished,
        )
        assertTrue(
            "Expected the scheduled scan to be ENQUEUED (RUNNING is accepted if " +
                "the device fired the first period early): ${info.state}",
            info.state == WorkInfo.State.ENQUEUED || info.state == WorkInfo.State.RUNNING,
        )
        assertEquals(
            "The scan must carry the app's real network constraint",
            NetworkType.CONNECTED,
            info.constraints.requiredNetworkType,
        )
        // WorkManager (2.12.0, verified in the pinned bytecode) initializes
        // WorkRequest.Builder's tag set with `workerClass.getName()` - the
        // worker class name IS the default tag. The tag set must be exactly
        // that: schedulePeriodic adds nothing else.
        assertEquals(
            "The tag set must be exactly the library's default worker-class tag",
            setOf(UpdatesScanWorker::class.java.name),
            info.tags,
        )

        val workDbFile = File(context.getNoBackupFilesDir(), WORK_DATABASE_NAME)
        assertTrue(
            "The persistent WorkManager database $workDbFile does not exist on disk",
            workDbFile.exists(),
        )

        // The persisted record: the ACTUAL worker class and 12-hour interval,
        // and the same work id as the API-level WorkInfo above.
        val row = persistedScanRow(workDbFile)
        assertEquals(
            "The persisted WorkSpec row must name the real worker class",
            UpdatesScanWorker::class.java.name,
            row.workerClassName,
        )
        assertEquals(
            "The persisted scan must have the 12-hour interval the app schedules",
            TWELVE_HOURS_MS,
            row.intervalMs,
        )
        assertEquals(
            "The persisted row must be the scheduled WorkInfo itself",
            info.id.toString(),
            row.workSpecId,
        )

        // The app's own production scheduling entry, exactly as every app
        // start takes it (ExistingPeriodicWorkPolicy.KEEP): re-schedules must
        // keep the SAME work id and never duplicate the job.
        UpdatesScanWorker.schedulePeriodic(context)
        val afterFirst = scheduledScan(workManager)
        assertEquals(1, afterFirst.size)
        assertEquals(
            "KEEP must keep the original work id (no delete-and-recreate)",
            info.id,
            afterFirst[0].id,
        )
        UpdatesScanWorker.schedulePeriodic(context)
        val afterSecond = scheduledScan(workManager)
        assertEquals("KEEP must keep exactly one scheduled scan", 1, afterSecond.size)
        assertEquals(info.id, afterSecond[0].id)
        val rowAfter = persistedScanRow(workDbFile)
        assertEquals(
            "KEEP must keep exactly one persisted row for the unique name",
            row,
            rowAfter,
        )
    }

    /**
     * Bounded poll for the committed unique work: Application.onCreate's
     * enqueue commits asynchronously on WorkManager's executor, and the test
     * can start within that window. This waits for a concrete condition (the
     * committed work info), never for a UI element.
     */
    private fun scheduledScan(workManager: WorkManager): List<WorkInfo> {
        val deadline = System.currentTimeMillis() + 5_000
        var infos: List<WorkInfo> = emptyList()
        while (System.currentTimeMillis() < deadline) {
            infos = workManager.getWorkInfosForUniqueWork(UNIQUE_SCAN_NAME).get()
            if (infos.isNotEmpty()) return infos
            Thread.sleep(50)
        }
        return workManager.getWorkInfosForUniqueWork(UNIQUE_SCAN_NAME).get()
    }

    /**
     * The persisted WorkSpec row for the unique scan name, read ONLY from the
     * real `androidx.work.workdb` file (read-only connection; the -wal/-shm
     * journals belong to the app's own files, so the attach is permitted).
     * Schema: androidx.work 2.12.0 - `WorkSpec(id, worker_class_name,
     * interval_duration)` joined with `WorkName(name, work_spec_id)`.
     */
    private fun persistedScanRow(workDbFile: File): PersistedScanRow {
        val db = SQLiteDatabase.openDatabase(
            workDbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY,
        )
        try {
            db.query(
                "WorkSpec ws JOIN WorkName wn ON ws.id = wn.work_spec_id",
                arrayOf("ws.id", "ws.worker_class_name", "ws.interval_duration"),
                "wn.name = ?",
                arrayOf(UNIQUE_SCAN_NAME),
                null,
                null,
                null,
            ).use { cursor ->
                assertTrue(
                    "Exactly one persisted WorkSpec row must exist for the unique " +
                        "scan name (found none)",
                    cursor.moveToFirst(),
                )
                val row = PersistedScanRow(
                    workSpecId = cursor.getString(0),
                    workerClassName = cursor.getString(1),
                    intervalMs = cursor.getLong(2),
                )
                assertFalse(
                    "Exactly one persisted WorkSpec row must exist for the unique " +
                        "scan name (found duplicates)",
                    cursor.moveToNext(),
                )
                return row
            }
        } finally {
            db.close()
        }
    }

    /** The persisted-row identity asserted above (a small value class). */
    private data class PersistedScanRow(
        val workSpecId: String,
        val workerClassName: String,
        val intervalMs: Long,
    )
}
