package org.readaloud.app

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class ReadAloudApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        installCrashHandler()
        // Phase 15: the updates scan is periodic, network-constrained work;
        // KEEP keeps a single scheduled scan across launches.
        org.readaloud.app.data.updates.UpdatesScanWorker.schedulePeriodic(this)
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