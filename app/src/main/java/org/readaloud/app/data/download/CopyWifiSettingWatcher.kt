// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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

    /**
     * Re-enqueue every COPYING job whose copy work is ENQUEUED (not RUNNING).
     * Finds pending work by the stable book tag + legacy unique name (never
     * only the new destination-hashed unique name) and snapshots the CURRENT
     * ABS destination from Settings for the replacement request (never
     * marker rows — those keep `UPLOAD_SENT`/`FAILED_PENDING_SCAN` and their
     * status is untouched here; `replace` is true only when every pending
     * item is ENQUEUED, so no RUNNING upload is ever cancelled).
     */
    private suspend fun reEnqueueWaitingCopies(wifiOnly: Boolean) {
        val workManager = androidx.work.WorkManager.getInstance(context)
        val settings = settingsRepository.settings.first()
        serverCopyRepository.observeCopies().first()
            .filter { it.status == CopyStatus.COPYING }
            .forEach { copy ->
                val pending = AbsCopyWorker.pendingBookCopyWork(workManager, copy.bookKey)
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
                        destination = AbsCopyDestination(
                            serverUrl = settings.absUrl,
                            libraryId = settings.absLibraryId,
                            folderId = settings.absFolderId,
                        ),
                        replace = true,
                    )
                }
            }
    }
}
