package org.readaloud.app.data.notifications

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.domain.repository.UpdateRepository

/**
 * The digest cadence job (plan Task 15.3): posts one summary notification
 * for the unseen, non-muted updates. The in-app feed is unaffected; a denied
 * permission posts nothing (the notifier enforces it).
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
        return runCatching {
            val settings = settingsRepository.settings.first()
            val unseen = updateRepository.observeEvents().first().filterNot { it.seen }
            val eligible = UpdateNotificationRules.eligible(unseen, settings.mutedUpdateTypes)
            if (UpdateNotificationRules.shouldPostDigest(
                    notificationsEnabled = settings.updateNotificationsEnabled,
                    digest = settings.updateDigest,
                    eligibleCount = eligible.size,
                )
            ) {
                notifier.postSummary(eligible)
            }
        }.fold(
            onSuccess = { Result.success() },
            onFailure = { Result.retry() },
        )
    }
}