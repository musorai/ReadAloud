// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton
import org.readaloud.app.data.download.DownloadForegroundStarter
import org.readaloud.app.di.DownloadModule

/**
 * Replaces [DownloadModule] in the instrumented-test graph: every download
 * worker runs with the RESTRICTED-LAUNCH fallback (F4.2) - the foreground
 * never starts and the worker must keep downloading as a plain worker. That
 * is exactly the production fallback path, exercised by every worker test.
 * The REAL starter's catch of `ForegroundServiceStartNotAllowedException` is
 * exercised separately, through [RestrictedForegroundUpdater] and
 * [androidx.work.testing.TestListenableWorkerBuilder] (worker tests).
 */
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [DownloadModule::class],
)
@Module
object FakeDownloadModule {

    /**
     * The restricted-launch fallback AND the ForegroundInfo capture (F4.11:
     * "ForegroundInfo set"): every info the workers ask for lands here, so a
     * test can assert the copy worker's dataSync notification exists.
     */
    @Provides
    @Singleton
    fun provideForegroundStarter(): DownloadForegroundStarter =
        object : DownloadForegroundStarter {
            override suspend fun start(worker: CoroutineWorker, info: ForegroundInfo): Boolean {
                FakeHolder.foregroundInfos.add(info)
                return false
            }
        }
}
