package org.readaloud.app.data.download

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.domain.repository.ServerCopyRepository
import org.readaloud.app.domain.repository.SettingsRepository

/**
 * The re-check round (minor 10): the M8 re-enqueue moved OUT of
 * LibraryViewModel - a ViewModel is alive only while its screen is, and a
 * Wi-Fi setting change made in Settings (a different screen) never reached a
 * dead library. This watcher observes the setting for the APP's lifetime
 * (started in [org.readaloud.app.ReadAloudApplication.onCreate] on the
 * application scope).
 */
@Singleton
class CopyWifiSettingWatcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val serverCopyRepository: ServerCopyRepository,
) {
    /**
     * M8: the copy's network constraint is fixed at enqueue, so a Wi-Fi
     * setting change re-enqueues the copies whose work is still ENQUEUED
     * (never a RUNNING upload) with the new constraint. Consecutive equal
     * values are skipped; the initial emission only records the baseline.
     */
    fun watch(scope: CoroutineScope) {
        scope.launch {
            var previous: Boolean? = null
            settingsRepository.settings
                .map { it.absWifiOnly }
                .distinctUntilChanged()
                .collect { wifiOnly ->
                    if (previous != null && previous != wifiOnly) {
                        reEnqueueWaitingCopies(wifiOnly)
                    }
                    previous = wifiOnly
                }
        }
    }

    /** Re-enqueue every COPYING job whose copy work is ENQUEUED (not RUNNING). */
    private suspend fun reEnqueueWaitingCopies(wifiOnly: Boolean) {
        val workManager = androidx.work.WorkManager.getInstance(context)
        serverCopyRepository.observeCopies().first()
            .filter { it.status == CopyStatus.COPYING }
            .forEach { copy ->
                val pending = workManager
                    .getWorkInfosForUniqueWork(AbsCopyWorker.workName(copy.bookKey))
                    .get()
                    .filter { !it.state.isFinished }
                if (pending.isNotEmpty() && pending.all { it.state == androidx.work.WorkInfo.State.ENQUEUED }) {
                    AbsCopyWorker.enqueue(
                        context = context,
                        bookKey = copy.bookKey,
                        bookId = copy.bookId,
                        source = copy.source,
                        title = copy.title,
                        author = copy.author,
                        keepLocal = false,
                        wifiOnly = wifiOnly,
                        replace = true,
                    )
                }
            }
    }
}
