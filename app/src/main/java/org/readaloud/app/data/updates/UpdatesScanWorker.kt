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
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return runCatching { scanner.scan() }
            .map { Result.success() }
            .getOrElse { Result.retry() }
    }

    companion object {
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