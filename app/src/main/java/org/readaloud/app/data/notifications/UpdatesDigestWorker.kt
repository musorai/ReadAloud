// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.notifications

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.domain.repository.UpdateRepository
import org.readaloud.app.util.catching

/**
 * The digest cadence job (plan Task 15.3, H22): posts one summary
 * notification for the unseen, non-muted updates. The in-app feed is
 * unaffected; a denied permission posts nothing (the notifier enforces it).
 *
 * The run is paced by the persisted [SettingsRepository.lastDigestAt] - a
 * run whose cadence period has not elapsed since the last delivered digest
 * succeeds without posting, so a WorkManager clock that fires early (doze
 * drift, a reschedule edge) never posts twice per period.
 */
@HiltWorker
class UpdatesDigestWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val updateRepository: UpdateRepository,
    private val settingsRepository: SettingsRepository,
    private val notifier: UpdateNotifier,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return catching {
            val settings = settingsRepository.settings.first()
            if (!UpdateNotificationRules.isDigestDue(
                    nowMs = System.currentTimeMillis(),
                    lastDigestAtMs = settingsRepository.lastDigestAt(),
                    periodMs = UpdateNotificationRules.digestPeriodMs(settings.updateDigest),
                )
            ) {
                // Inside the period: skip quietly, the schedule stays.
                return@catching Result.success()
            }
            val unseen = updateRepository.observeEvents().first().filterNot { it.seen }
            val eligible = UpdateNotificationRules.eligible(unseen, settings.mutedUpdateTypes)
            if (UpdateNotificationRules.shouldPostDigest(
                    notificationsEnabled = settings.updateNotificationsEnabled,
                    digest = settings.updateDigest,
                    eligibleCount = eligible.size,
                ) &&
                // H22: the marker advances only when the notification really
                // went out - a denied permission or a failed notify leaves the
                // schedule untouched.
                notifier.postSummary(eligible)
            ) {
                settingsRepository.setLastDigestAt(System.currentTimeMillis())
            }
            Result.success()
        }.getOrElse { Result.retry() }
    }
}
