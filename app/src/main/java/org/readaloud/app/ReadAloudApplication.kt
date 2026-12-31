// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app

import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.readaloud.app.data.imports.LibraryAudioRepository
import org.readaloud.app.data.local.db.DatabaseOpenRecoveryException
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.portability.PortableDiscoveryRepository
import org.readaloud.app.di.ApplicationScope
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.ui.screens.recovery.SafeModeRecoveryActivity
import org.readaloud.app.util.catching

@HiltAndroidApp
class ReadAloudApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    /* Lazy graph edges keep DAOs/repositories unopened until the safety-copy
       factory's real open boundary has succeeded. */
    @Inject
    lateinit var database: Lazy<ReadAloudDatabase>

    @Inject
    lateinit var libraryAudio: Lazy<LibraryAudioRepository>

    @Inject
    lateinit var portableDiscovery: Lazy<PortableDiscoveryRepository>

    @Inject
    lateinit var digestScheduler: Lazy<org.readaloud.app.data.notifications.UpdateDigestScheduler>

    @Inject
    lateinit var absSessionBootstrap: Lazy<org.readaloud.app.data.remote.abs.AbsSessionBootstrap>

    @Inject
    lateinit var libroFmSessionBootstrap: Lazy<org.readaloud.app.data.remote.librofm.LibroFmSessionBootstrap>

    @Inject
    lateinit var litresSessionBootstrap: Lazy<org.readaloud.app.data.remote.litres.LitresSessionBootstrap>

    @Inject
    lateinit var downloadRepository: Lazy<DownloadRepository>

    @Inject
    lateinit var copyWifiSettingWatcher: Lazy<org.readaloud.app.data.download.CopyWifiSettingWatcher>

    @Inject
    @ApplicationScope
    lateinit var appScope: CoroutineScope

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        installCrashHandler()
        appScope.launch {
            try {
                // T27's wrapper throws DatabaseOpenRecoveryException at this actual
                // Room open, after creating any verified pre-migration copy.
                withContext(Dispatchers.IO) { database.get().openHelper.writableDatabase }
            } catch (failure: DatabaseOpenRecoveryException) {
                startActivity(
                    SafeModeRecoveryActivity.createIntent(this@ReadAloudApplication, failure).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    },
                )
                return@launch
            }
            bootstrapAfterDatabaseOpen()
        }
    }

    private fun bootstrapAfterDatabaseOpen() {
        appScope.launch { catching { absSessionBootstrap.get().awaitReady() } }
        appScope.launch { catching { libroFmSessionBootstrap.get().awaitReady() } }
        appScope.launch { catching { litresSessionBootstrap.get().awaitReady() } }
        // Periodic work, reconcilers and sync consumers are deliberately not
        // scheduled on a failed open, where they would immediately retry Room.
        org.readaloud.app.data.updates.UpdatesScanWorker.schedulePeriodic(this)
        digestScheduler.get().reschedule()
        org.readaloud.app.data.download.DownloadReconcilerWorker.schedule(this)
        appScope.launch { catching { downloadRepository.get().enforceCacheLimit() } }
        copyWifiSettingWatcher.get().watch(appScope)
        appScope.launch { catching { libraryAudio.get().maintainSchedule() } }
        appScope.launch { catching { portableDiscovery.get().recoverPendingRestore() } }
    }

    /** Logs then delegates to the platform handler; recovery failures never delete user data. */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e("ReadAloudCrash", "Uncaught exception on thread ${thread.name}", throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }
}
