// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.notifications

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readaloud.app.di.DigestSchedulerScope
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching

/**
 * Keeps the digest worker in sync with the chosen cadence (H22, plan Task
 * 15.3): OFF cancels, DAILY/WEEKLY schedule a unique periodic job. Each
 * cadence owns its own unique work name, so a change cancels the old
 * cadence's job and enqueues the new one - `UPDATE` never applies.
 *
 * Call sites: app start and every notifications/digest settings change.
 * The rules:
 * - A FRESH enqueue (first schedule, or a cadence change) starts with an
 *   initial delay that waits out the remainder of the current period
 *   ([UpdateNotificationRules.freshEnqueueDelayMs]): the first run never
 *   lands before [SettingsRepository.lastDigestAt] + period, and a fresh
 *   install waits a full period. WorkManager's own first-period behavior is
 *   not relied on.
 * - An apply over an existing job of the SAME cadence is idempotent: KEEP
 *   keeps the scheduled work untouched, with its clock.
 * - The cancellations and the enqueue are awaited before [applyNow] returns,
 *   so callers (and tests) observe the settled schedule.
 *
 * The scope is injected under [DigestSchedulerScope]; [reschedule] returns
 * its job, and [applyNow] is the synchronous entry for callers that must
 * wait.
 */
@Singleton
class UpdateDigestScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    @DigestSchedulerScope private val scope: CoroutineScope,
) {
    /** Serializes applies so two rapid setting changes cannot interleave. */
    private val mutex = Mutex()

    /** Fire-and-forget sync on the scheduler's scope; the job is returned. */
    fun reschedule(): Job = scope.launch { catching { applyNow() } }

    /** The synchronous apply: reads the cadence and reconciles WorkManager. */
    internal suspend fun applyNow() {
        mutex.withLock {
            val digest = settingsRepository.settings.first().updateDigest
            apply(digest)
        }
    }

    private suspend fun apply(digest: UpdateDigest) {
        val workManager = WorkManager.getInstance(context)
        // Cancel every cadence EXCEPT the selected one: its job (when one is
        // already scheduled from an earlier run or process) survives with its
        // original clock under KEEP.
        UpdateDigest.entries.filterNot { it == digest }.forEach { mode ->
            workManager.cancelUniqueWork(uniqueName(mode)).result.await()
        }
        if (digest == UpdateDigest.OFF) return
        // One unique periodic job per cadence. KEEP keeps a single scheduled
        // run across reschedules; a FRESH enqueue waits out the current
        // period (see the class KDoc), so a new schedule never fires early.
        val builder = if (digest == UpdateDigest.DAILY) {
            PeriodicWorkRequestBuilder<UpdatesDigestWorker>(1, TimeUnit.DAYS)
        } else {
            PeriodicWorkRequestBuilder<UpdatesDigestWorker>(7, TimeUnit.DAYS)
        }
        val delayMs = UpdateNotificationRules.freshEnqueueDelayMs(
            nowMs = System.currentTimeMillis(),
            lastDigestAtMs = settingsRepository.lastDigestAt(),
            periodMs = UpdateNotificationRules.digestPeriodMs(digest),
        )
        val periodic = builder
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(
                androidx.work.Data.Builder().putString(KEY_DIGEST, digest.name).build(),
            )
            .build()
        workManager
            .enqueueUniquePeriodicWork(uniqueName(digest), ExistingPeriodicWorkPolicy.KEEP, periodic)
            .result
            .await()
    }

    companion object {
        const val KEY_DIGEST = "digest"
        fun uniqueName(mode: UpdateDigest) = "updates-digest-${mode.name}"
    }
}
