// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Seam over [CoroutineWorker.setForeground] (review remediation plan F4.2,
 * finding A10): a download worker runs with a `dataSync` foreground so a long
 * unit (an akniga book is one multi-hour file) is not killed by the 10-minute
 * background budget. Background starts are the NORMAL case here (the user
 * tapped Download and left the app), and Android forbids those when the
 * launch is restricted: the starter reports failure and the worker continues
 * as a plain worker instead.
 */
interface DownloadForegroundStarter {
    /** @return true when the foreground service actually started. */
    suspend fun start(worker: CoroutineWorker, info: ForegroundInfo): Boolean
}

@Singleton
class RealDownloadForegroundStarter @Inject constructor() : DownloadForegroundStarter {

    override suspend fun start(worker: CoroutineWorker, info: ForegroundInfo): Boolean =
        try {
            worker.setForeground(info)
            true
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException IS-A
            // IllegalStateException (API 31+): a restricted background launch
            // is expected, not a crash. Continue without the foreground.
            false
        }
}
