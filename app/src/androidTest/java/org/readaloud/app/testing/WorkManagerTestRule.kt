// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import androidx.hilt.work.HiltWorkerFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.impl.WorkManagerImpl
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.UUID
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * WorkManager for instrumented tests (review remediation plan F0.3, findings
 * A2/B25; the worker tests from F1.7 on run under it).
 *
 * The manifest removes WorkManager's default initializer because the real app
 * configures it itself (`ReadAloudApplication` is a `Configuration.Provider`).
 * Tests run under `HiltTestApplication`, which is not, so outside this rule
 * `WorkManager.getInstance()` throws.
 *
 * The rule installs `WorkManagerTestInitHelper`'s WorkManager with a
 * [Configuration] that
 * - creates workers through the [HiltWorkerFactory] of the CURRENT test's
 *   component (fakes and the pinned in-memory database included), and
 * - uses a [SynchronousExecutor] for the work manager's executor, so its own
 *   tasks (enqueue, cancellation, starting a worker, a chain a worker
 *   continues) run on the calling thread instead of on the real main thread.
 *
 * Every use gets a fresh in-memory work database (that is what the test
 * helper builds), so a test starts from an empty queue whatever an earlier
 * test enqueued. After the test everything it left is cancelled, the teardown
 * waits (bounded) until no worker is RUNNING any more, then the database is
 * closed and WorkManager is back to "not initialized".
 *
 * `SynchronousExecutor` makes the *scheduling* synchronous, not the worker:
 * a `CoroutineWorker` runs `doWork()` on `Dispatchers.Default`, and the
 * futures of `getWorkInfoById` and friends resolve to the state there and
 * then. Wait for a worker with [awaitFinishedWork], never with a single
 * `getWorkInfoById(...).get()`.
 *
 * Use it as the rule ordered after `HiltAndroidRule`:
 *
 * ```
 * @get:Rule(order = 0) val hiltRule = HiltAndroidRule(this)
 * @get:Rule(order = 1) val workManagerRule = WorkManagerTestRule()
 * ```
 *
 * It takes no arguments on purpose. A rule's statement runs BEFORE the test's
 * `hiltRule.inject()` in `@Before` (Hilt injects only when asked), so an
 * `@Inject`-ed field of the test is not set yet at that point; the rule reads
 * the factory from the test component through [HiltWorkerFactoryEntryPoint]
 * instead. Hilt creates the component on first use (here or at `inject()`),
 * once per test method, so workers and test share one component. The factory
 * itself is an unscoped binding: the test's own injected one is another
 * instance of the same component, not the same object.
 */
// WorkManagerImpl.setDelegate is library-group API. It is the only way to take
// the test WorkManager down again (WorkManagerTestInitHelper offers none), and
// the helper itself uses it to install the test instance.
@SuppressLint("RestrictedApi")
class WorkManagerTestRule : TestRule {

    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                forgetWorkManager()

                val workerFactory = EntryPointAccessors
                    .fromApplication(context, HiltWorkerFactoryEntryPoint::class.java)
                    .workerFactory()
                WorkManagerTestInitHelper.initializeTestWorkManager(context, testConfiguration(workerFactory))
                val workManager = WorkManager.getInstance(context)
                var failure: Throwable? = null
                try {
                    base.evaluate()
                } catch (t: Throwable) {
                    failure = t
                    throw t
                } finally {
                    try {
                        // Stop whatever the test left running, so no worker
                        // outlives the database it writes to. A failure here
                        // must not hide the failure of the test itself.
                        workManager.cancelAllWork().result.get()
                        // cancelAllWork flips the states in the work database
                        // at once, but a CoroutineWorker inside doWork() keeps
                        // running until it observes the stop at its next
                        // suspension point. Closing the database under such a
                        // worker crashes it ("database already closed"), so
                        // wait until nothing is RUNNING before the close.
                        awaitNoRunningWork(workManager)
                    } catch (cleanup: Throwable) {
                        failure?.addSuppressed(cleanup) ?: throw cleanup
                    } finally {
                        forgetWorkManager()
                    }
                }
            }
        }

    private fun testConfiguration(workerFactory: HiltWorkerFactory): Configuration =
        Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setExecutor(SynchronousExecutor())
            .build()

    /**
     * Waits (bounded) until no [WorkInfo] is RUNNING. A cancelled
     * `CoroutineWorker` finishes only once its coroutine reaches the next
     * suspension point, so this is what separates "marked cancelled" from
     * "the worker is out of `doWork()`" (see the teardown above).
     *
     * @throws AssertionError when a worker is still RUNNING after [timeoutMs]
     */
    private fun awaitNoRunningWork(workManager: WorkManager, timeoutMs: Long = 5_000) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            if (workManager.getWorkInfos(
                    WorkQuery.Builder.fromStates(listOf(WorkInfo.State.RUNNING)).build(),
                ).get().isEmpty()
            ) return
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) {
                throw AssertionError(
                    "a worker is still RUNNING ${timeoutMs}ms after cancelAllWork; " +
                        "the work database would be closed under it",
                )
            }
            SystemClock.sleep(minOf(POLL_INTERVAL_MS, remaining))
        }
    }

    /**
     * Closes the database of the WorkManager currently installed (a no-op
     * when there is none) and removes the instance, which leaves the process
     * exactly as it was before the rule ran: without a WorkManager.
     */
    private fun forgetWorkManager() {
        WorkManagerTestInitHelper.closeWorkDatabase()
        WorkManagerImpl.setDelegate(null)
    }
}

/** The test component's worker factory, readable before the test is injected. */
@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface HiltWorkerFactoryEntryPoint {
    fun workerFactory(): HiltWorkerFactory
}

/**
 * Waits until the work [id] is finished and returns its last [WorkInfo].
 *
 * Polls, because the futures of `WorkManager` resolve to the state at the
 * time of the call: with the rule's synchronous executor `getWorkInfoById`
 * returns at once, with RUNNING while a `CoroutineWorker` is still in
 * `doWork()`.
 *
 * @throws AssertionError when the work is not finished within [timeoutMillis]
 */
fun WorkManager.awaitFinishedWork(id: UUID, timeoutMillis: Long = 15_000): WorkInfo {
    val deadline = SystemClock.elapsedRealtime() + timeoutMillis
    while (true) {
        val info = getWorkInfoById(id).get()
        if (info != null && info.state.isFinished) return info
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0) {
            throw AssertionError(
                "work $id did not finish within ${timeoutMillis}ms; last state ${info?.state}",
            )
        }
        Thread.sleep(minOf(POLL_INTERVAL_MS, remaining))
    }
}

/**
 * A [androidx.work.ForegroundUpdater] that fails the foreground start exactly
 * the way a restricted background launch does in production (F4.2): the
 * future fails with `ForegroundServiceStartNotAllowedException` on API 31+
 * (an `IllegalStateException` subclass) or a plain `IllegalStateException`
 * below. Wire it through [androidx.work.testing.TestListenableWorkerBuilder]
 * to exercise the real [org.readaloud.app.data.download.DownloadForegroundStarter]
 * catch: the worker must continue as a plain worker.
 */
class RestrictedForegroundUpdater : androidx.work.ForegroundUpdater {
    override fun setForegroundAsync(
        context: Context,
        id: UUID,
        info: androidx.work.ForegroundInfo,
    ): com.google.common.util.concurrent.ListenableFuture<Void> =
        androidx.concurrent.futures.CallbackToFutureAdapter.getFuture { completer ->
            completer.setException(
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    android.app.ForegroundServiceStartNotAllowedException(
                        "restricted background start (test)",
                    )
                } else {
                    IllegalStateException("restricted background start (test)")
                },
            )
            null
        }
}

private const val POLL_INTERVAL_MS = 20L