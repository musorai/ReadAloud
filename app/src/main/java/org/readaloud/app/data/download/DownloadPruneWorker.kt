// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.download

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * A do-nothing worker: enqueued with `ExistingWorkPolicy.APPEND_OR_REPLACE`
 * under a FAILED unit's unique name to delete that failed chain from the work
 * database outright (review round on 2fe45e0, minor 1 - the prune must stay
 * scoped to ONE book: WorkManager's global pruneWork() would remove every
 * other book's finished records and their Retry offers). Carries no download
 * tags, so the visible-state query (F4.3) never sees it.
 */
class DownloadPruneWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {
    override fun doWork(): Result = Result.success()
}
