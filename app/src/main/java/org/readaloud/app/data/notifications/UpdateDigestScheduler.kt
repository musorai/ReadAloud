package org.readaloud.app.data.notifications

import android.content.Context
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * Keeps the digest worker in sync with the chosen cadence (plan Task 15.3):
 * OFF cancels, DAILY/WEEKLY schedule a unique periodic job. Called from app
 * start and whenever the digest setting changes, so the schedule never drifts
 * from the setting.
 */
@Singleton
class UpdateDigestScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun reschedule() {
        scope.launch {
            // Best-effort: a WorkManager-less environment (tests, early start)
            // must never crash the settings flow.
            runCatching {
                val digest = settingsRepository.settings.first().updateDigest
                apply(digest)
            }
        }
    }

    private fun apply(digest: UpdateDigest) {
        val workManager = WorkManager.getInstance(context)
        // Cancel every cadence job first; only the selected one (if any) runs.
        UpdateDigest.entries.forEach { mode ->
            workManager.cancelUniqueWork(uniqueName(mode))
        }
        if (digest == UpdateDigest.OFF) return
        // One unique periodic job per cadence; KEEP keeps a single scheduled
        // run across reschedules.
        val builder = if (digest == UpdateDigest.DAILY) {
            androidx.work.PeriodicWorkRequestBuilder<UpdatesDigestWorker>(
                1, java.util.concurrent.TimeUnit.DAYS,
            )
        } else {
            androidx.work.PeriodicWorkRequestBuilder<UpdatesDigestWorker>(
                7, java.util.concurrent.TimeUnit.DAYS,
            )
        }
        val periodic = builder
            .setInputData(
                androidx.work.Data.Builder().putString(KEY_DIGEST, digest.name).build(),
            )
            .build()
        workManager.enqueueUniquePeriodicWork(
            uniqueName(digest),
            androidx.work.ExistingPeriodicWorkPolicy.KEEP,
            periodic,
        )
    }

    companion object {
        const val KEY_DIGEST = "digest"
        fun uniqueName(mode: UpdateDigest) = "updates-digest-${mode.name}"
    }
}