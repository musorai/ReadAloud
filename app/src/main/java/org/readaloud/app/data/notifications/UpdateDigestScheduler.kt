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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * - The first apply of a process (a "cold start") cancels ONLY the
 *   non-selected cadences and enqueues the selected one with KEEP, so an
 *   already-scheduled job keeps its clock: a restart never resets (or fires)
 *   the digest.
 * - A reschedule whose cadence equals the one this process last applied
 *   (the notifications toggle, repeat calls) touches WorkManager not at all.
 */
@Singleton
class UpdateDigestScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Serializes applies so two rapid setting changes cannot race. */
    private val mutex = Mutex()

    /**
     * The cadence this process last applied; null until the first apply.
     * Process-lifetime state on purpose: every process start re-applies the
     * setting against WorkManager (the cold-start rule above).
     */
    private var lastApplied: UpdateDigest? = null

    fun reschedule() {
        scope.launch {
            // Best-effort: a WorkManager-less environment (tests, early start)
            // must never crash the settings flow.
            catching {
                mutex.withLock {
                    val digest = settingsRepository.settings.first().updateDigest
                    if (digest == lastApplied) return@catching
                    apply(digest)
                    lastApplied = digest
                }
            }
        }
    }

    private fun apply(digest: UpdateDigest) {
        val workManager = WorkManager.getInstance(context)
        // Cancel every cadence EXCEPT the selected one: its job (when one is
        // already scheduled from an earlier run or process) survives with its
        // original clock under KEEP.
        UpdateDigest.entries.filterNot { it == digest }.forEach { mode ->
            workManager.cancelUniqueWork(uniqueName(mode))
        }
        if (digest == UpdateDigest.OFF) return
        // One unique periodic job per cadence; KEEP keeps a single scheduled
        // run across reschedules instead of resetting its period.
        val builder = if (digest == UpdateDigest.DAILY) {
            PeriodicWorkRequestBuilder<UpdatesDigestWorker>(1, TimeUnit.DAYS)
        } else {
            PeriodicWorkRequestBuilder<UpdatesDigestWorker>(7, TimeUnit.DAYS)
        }
        val periodic = builder
            .setInputData(
                androidx.work.Data.Builder().putString(KEY_DIGEST, digest.name).build(),
            )
            .build()
        workManager.enqueueUniquePeriodicWork(
            uniqueName(digest),
            ExistingPeriodicWorkPolicy.KEEP,
            periodic,
        )
    }

    companion object {
        const val KEY_DIGEST = "digest"
        fun uniqueName(mode: UpdateDigest) = "updates-digest-${mode.name}"
    }
}
