package org.readaloud.app

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.readaloud.app.data.imports.LibraryAudioRepository
import org.readaloud.app.data.portability.PortableDiscoveryRepository
import org.readaloud.app.di.ApplicationScope
import org.readaloud.app.domain.repository.DownloadRepository
import org.readaloud.app.util.catching

@HiltAndroidApp
class ReadAloudApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var libraryAudio: LibraryAudioRepository

    @Inject
    lateinit var portableDiscovery: PortableDiscoveryRepository

    @Inject
    lateinit var digestScheduler: org.readaloud.app.data.notifications.UpdateDigestScheduler

    @Inject
    lateinit var absSessionBootstrap: org.readaloud.app.data.remote.abs.AbsSessionBootstrap

    @Inject
    lateinit var libroFmSessionBootstrap: org.readaloud.app.data.remote.librofm.LibroFmSessionBootstrap

    @Inject
    lateinit var litresSessionBootstrap: org.readaloud.app.data.remote.litres.LitresSessionBootstrap

    @Inject
    lateinit var downloadRepository: DownloadRepository

    @Inject
    lateinit var copyWifiSettingWatcher: org.readaloud.app.data.download.CopyWifiSettingWatcher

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
        // F3.1 (H10): restore the Audiobookshelf session (token, host and the
        // storage migrations) eagerly, so every consumer — UI, playback queue,
        // workers — finds the credentials in place instead of reading storage
        // per process. The call is idempotent; later awaitReady() calls are
        // immediate. A storage failure degrades to no session; it must never
        // crash the app at startup (minor 7).
        appScope.launch {
            catching { absSessionBootstrap.awaitReady() }
        }
        // LIBROFM plan L2.2: the libro.fm session restores eagerly too (the
        // download/copy workers and the repository owned paths await the
        // same bootstrap in their own processes). Idempotent; a storage
        // failure degrades to no session.
        appScope.launch {
            catching { libroFmSessionBootstrap.awaitReady() }
        }
        // LITRES plan LI4.2: the Litres session restores eagerly too (the
        // download/copy workers and the repository entitled paths await the
        // same bootstrap in their own processes). Idempotent; a storage
        // failure degrades to no session.
        appScope.launch {
            catching { litresSessionBootstrap.awaitReady() }
        }
        // Phase 15: the updates scan is periodic, network-constrained work;
        // KEEP keeps a single scheduled scan across launches. The digest
        // schedule re-syncs with the setting on every start.
        org.readaloud.app.data.updates.UpdatesScanWorker.schedulePeriodic(this)
        digestScheduler.reschedule()
        // F4.6: the one-off download reconciler runs once per start under the
        // network constraint (it waits for connectivity offline).
        org.readaloud.app.data.download.DownloadReconcilerWorker.schedule(this)
        // F4.5: the cache limit is enforced once at app start (and after each
        // completed download unit, from the worker).
        appScope.launch {
            catching { downloadRepository.enforceCacheLimit() }
        }
        // M8 (the re-check round, minor 10): the Wi-Fi-only setting is
        // observed for the APP's lifetime - a setting change made in Settings
        // re-enqueues the waiting copies even when no library screen exists.
        copyWifiSettingWatcher.watch(appScope)
        appScope.launch { catching { libraryAudio.maintainSchedule() } }
        appScope.launch { catching { portableDiscovery.recoverPendingRestore() } }
    }

    /**
     * Global uncaught exception handler (plan Task 6.2): logs the crash with a
     * marker tag, then delegates to the default handler so the system still
     * shows its standard recoverable "app keeps stopping" dialog. No silent
     * crashes; logcat greps for ReadAloudCrash to find them.
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e("ReadAloudCrash", "Uncaught exception on thread ${thread.name}", throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }
}
