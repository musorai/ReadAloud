// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.readaloud.app.data.notifications.UpdatesDigestWorker

/** Tag of the work these tests enqueue; nothing else in the suite uses it. */
internal const val WORK_MANAGER_RULE_TEST_TAG = "work-manager-rule-test"

/**
 * [WorkManagerTestRule] proof (review remediation plan F0.3): under the rule
 * WorkManager exists in the test process, starts the test from an empty
 * queue, is configured as the plan requires (the test component's
 * `HiltWorkerFactory`, a synchronous executor), and runs a `@HiltWorker` built
 * by that factory to completion.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class WorkManagerTestRuleTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // Inner rule: its statement runs before @Before, i.e. before inject().
    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    // Innermost: reads the test component the way the rule does, also before
    // inject(), and keeps what it saw for the test below.
    @get:Rule(order = 2)
    val componentProbe = ComponentProbeRule()

    /** The test graph's settings store: a singleton of the test component. */
    @Inject
    lateinit var settingsDataStore: DataStore<Preferences>

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        hiltRule.inject()
        FakeHolder.reset()
        ThreadRecordingWorker.ranOn.set(null)
    }

    @Test
    fun workManagerIsInitializedForTheTestProcess() {
        // HiltTestApplication is no Configuration.Provider and the manifest
        // removes the default initializer: without the rule this throws.
        assertNotNull(WorkManager.getInstance(context))
        // The test scheduler (TestDriver) is what makes delayed or
        // constraint-bound work controllable from a test.
        assertNotNull(WorkManagerTestInitHelper.getTestDriver(context))
    }

    @Test
    fun theTestApplicationIsNoConfigurationProvider() {
        // The condition the rule exists for.
        assertTrue(context !is Configuration.Provider)
    }

    @Test
    fun aRuleReadsTheComponentThatInjectLaterHandsTheTest() {
        // The premise of the rule: it reads the worker factory through an
        // entry point BEFORE the test is injected. What a binding resolved
        // that way (the probe rule saw the settings store) is the very
        // instance this test was then injected with - one component per test
        // method, created on first use.
        assertNotNull("the probe rule did not run", componentProbe.settingsDataStore)
        assertSame(settingsDataStore, componentProbe.settingsDataStore)
    }

    @Test
    fun theQueueIsEmptyWhenTheTestStarts() {
        val queued = WorkManager.getInstance(context).getWorkInfosByTag(WORK_MANAGER_RULE_TEST_TAG).get()
        assertEquals(emptyList<WorkInfo>(), queued)
    }

    /**
     * A plain [Worker] runs `doWork()` on WorkManager's own executor - the
     * one the app would point at the real main thread. The rule replaces it
     * with a synchronous executor, so the work runs on the calling thread and
     * has finished by the time `enqueue` returns; nothing waits on the main
     * looper, which a test thread would have to pump.
     */
    @Test
    fun workRunsOnTheCallingThreadAndHasFinishedWhenEnqueueReturns() {
        val request = OneTimeWorkRequestBuilder<ThreadRecordingWorker>()
            .addTag(WORK_MANAGER_RULE_TEST_TAG)
            .build()

        WorkManager.getInstance(context).enqueue(request).result.get()

        assertEquals(
            "a plain worker must run on the thread that enqueued it",
            Thread.currentThread(),
            ThreadRecordingWorker.ranOn.get(),
        )
        val info = WorkManager.getInstance(context).getWorkInfoById(request.id).get()
        assertEquals(WorkInfo.State.SUCCEEDED, info!!.state)
    }

    /**
     * `UpdatesDigestWorker` has an `@AssistedInject` constructor with three
     * injected dependencies that only the test graph provides, and only the
     * `HiltWorkerFactory` can build it (the default factory fails the work
     * with "Could not instantiate"). SUCCEEDED therefore shows that workers
     * are created through the test component's factory.
     */
    @Test
    fun aHiltWorkerIsBuiltByTheTestGraphAndRunsToCompletion() {
        val workManager = WorkManager.getInstance(context)
        val request = OneTimeWorkRequestBuilder<UpdatesDigestWorker>()
            .addTag(WORK_MANAGER_RULE_TEST_TAG)
            .build()

        workManager.enqueue(request).result.get()
        // doWork() runs on Dispatchers.Default even under the synchronous
        // executor: the state right after enqueue is RUNNING, not the result.
        val info = workManager.awaitFinishedWork(request.id)

        assertEquals(WorkInfo.State.SUCCEEDED, info.state)
        // Finished work stays queryable (it is pruned by age, not at once).
        val byTag = workManager.getWorkInfosByTag(WORK_MANAGER_RULE_TEST_TAG).get()
        assertEquals(listOf(request.id), byTag.map { it.id })
    }

    @Test
    fun delayedWorkWaitsAndCancellingItEndsItAsCancelled() {
        val workManager = WorkManager.getInstance(context)
        // A pending delay holds the work back until the TestDriver releases
        // it, so nothing is running while it is cancelled.
        val request = OneTimeWorkRequestBuilder<UpdatesDigestWorker>()
            .setInitialDelay(1, TimeUnit.DAYS)
            .addTag(WORK_MANAGER_RULE_TEST_TAG)
            .build()
        workManager.enqueue(request).result.get()
        assertEquals(WorkInfo.State.ENQUEUED, workManager.getWorkInfoById(request.id).get()!!.state)

        workManager.cancelAllWork().result.get()

        assertEquals(WorkInfo.State.CANCELLED, workManager.awaitFinishedWork(request.id).state)
    }

    /** Records the thread WorkManager ran it on; built by the default factory. */
    class ThreadRecordingWorker(appContext: Context, params: WorkerParameters) :
        Worker(appContext, params) {

        override fun doWork(): Result {
            ranOn.set(Thread.currentThread())
            return Result.success()
        }

        companion object {
            val ranOn = AtomicReference<Thread?>()
        }
    }

    /** A binding of the test component, readable through an entry point. */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    internal interface TestGraphProbe {
        fun settingsDataStore(): DataStore<Preferences>
    }

    /** Reads a test-component binding before the test (and `inject()`) runs. */
    class ComponentProbeRule : TestRule {
        var settingsDataStore: DataStore<Preferences>? = null
            private set

        override fun apply(base: Statement, description: Description): Statement =
            object : Statement() {
                override fun evaluate() {
                    val context = ApplicationProvider.getApplicationContext<Context>()
                    settingsDataStore =
                        EntryPointAccessors.fromApplication(context, TestGraphProbe::class.java)
                            .settingsDataStore()
                    base.evaluate()
                }
            }
    }
}
