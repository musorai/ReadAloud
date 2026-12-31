// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.updates

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.util.catching
import java.util.concurrent.TimeUnit

/**
 * Periodic scan for the Your Updates feed (plan Task 15.3): every 12 hours,
 * on network. The scan itself lives in [UpdateScanner] so it is testable
 * without WorkManager; this worker only schedules and reports.
 */
@HiltWorker
class UpdatesScanWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val scanner: UpdateScanner,
    private val settingsRepository: org.readaloud.app.domain.repository.SettingsRepository,
    private val notifier: org.readaloud.app.data.notifications.UpdateNotifier,
    private val searchCacheDao: org.readaloud.app.data.local.db.dao.SearchCacheDao,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val created = catching { scanner.scan() }
            .getOrElse { return Result.retry() }
        notifyIfSelected(created)
        pruneSearchCache()
        return Result.success()
    }

    /**
     * F9.3 (M50, D8): the periodic scan also prunes the search cache by age.
     * Runs only after a SUCCESSFUL scan; a pruning failure must never fail
     * or retry the scan - the cache is self-healing (fresh rows keep
     * landing, stale rows are filtered on read) - so it is contained behind
     * [catching] and logged. Only the search cache is pruned: update_events
     * own their lifetime through the trash and playback positions are never
     * pruned (D8); scan_seen pruning by age already lives in the scanner
     * (F8.4).
     */
    private suspend fun pruneSearchCache() {
        catching {
            searchCacheDao.deleteExpired(System.currentTimeMillis() - SEARCH_CACHE_RETENTION_MS)
        }.onFailure {
            android.util.Log.w(TAG, "search cache pruning failed; the scan result is unaffected", it)
        }
    }

    /**
     * Digest OFF posts as soon as a scan creates events; DAILY/WEEKLY defer
     * the summary to the digest job. The pure decision lives in
     * [UpdateNotificationRules.toPostOnScan] (review remediation F8.6/M42):
     * only the events THIS scan created are considered, so an old unseen
     * event never triggers a post, and muted types never notify - the feed
     * keeps every event either way.
     */
    private suspend fun notifyIfSelected(created: List<UpdateEvent>) {
        val eligible = org.readaloud.app.data.notifications.UpdateNotificationRules
            .toPostOnScan(created, settingsRepository.settings.first())
        if (eligible.isNotEmpty()) {
            notifier.postSummary(eligible)
        }
    }

    companion object {
        private const val TAG = "UpdatesScanWorker"

        /**
         * F9.3/D8: search cache rows live ONE DAY. The online TTL is an hour
         * (the repositories' CACHE_TTL_MS); the longer retention keeps a day
         * of offline fallback cache useful while still bounding growth.
         */
        internal const val SEARCH_CACHE_RETENTION_MS = 24L * 60 * 60 * 1000

        private const val UNIQUE_NAME = "updates-periodic-scan"

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<UpdatesScanWorker>(12, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        /** One-off scan (tests and manual refresh). */
        fun scanNow(context: Context) {
            val request = androidx.work.OneTimeWorkRequestBuilder<UpdatesScanWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context).enqueue(request)
        }
    }
}