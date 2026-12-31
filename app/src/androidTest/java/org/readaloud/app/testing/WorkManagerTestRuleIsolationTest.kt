// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.readaloud.app.data.notifications.UpdatesDigestWorker

/**
 * [WorkManagerTestRule] isolation proof (review remediation plan F0.3): work
 * left behind by one use of the rule is never seen by the next use, and
 * between two uses the process is back without a WorkManager.
 *
 * This class does not carry the rule as a `@Rule`: it applies it by hand
 * (twice in one test), because a rule of the class would enclose both uses.
 * The hand-applied rule runs inside the test body; that the rule also works
 * in its normal place, before the test is injected, is shown by every test of
 * [WorkManagerTestRuleTest].
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class WorkManagerTestRuleIsolationTest {

    // The rule needs the Hilt rule to have started this test (the component
    // manager is what it reads the worker factory from).
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        FakeHolder.reset()
    }

    /** Applies a fresh [rule] around [block], the way JUnit applies one. */
    private fun runUnder(rule: WorkManagerTestRule, block: () -> Unit) {
        val statement = object : Statement() {
            override fun evaluate() = block()
        }
        rule
            .apply(statement, Description.createTestDescription(javaClass, "underTheRule"))
            .evaluate()
    }

    private fun enqueueTaggedWork(workManager: WorkManager) {
        workManager.enqueue(
            OneTimeWorkRequestBuilder<UpdatesDigestWorker>()
                .addTag(WORK_MANAGER_RULE_TEST_TAG)
                .build(),
        ).result.get()
    }

    private fun taggedWork() =
        WorkManager.getInstance(context).getWorkInfosByTag(WORK_MANAGER_RULE_TEST_TAG).get()

    @Test
    fun withoutTheRuleWorkManagerIsNotInitialized() {
        // HiltTestApplication is no Configuration.Provider and the manifest
        // removes the default initializer.
        assertThrows(IllegalStateException::class.java) { WorkManager.getInstance(context) }
    }

    @Test
    fun aSecondUseStartsFromAnEmptyQueueAndLeavesNoWorkManagerBehind() {
        // First use: leave work behind.
        runUnder(WorkManagerTestRule()) {
            enqueueTaggedWork(WorkManager.getInstance(context))
            assertFalse("the first use enqueued work", taggedWork().isEmpty())
        }

        // After a use the process is as it was before it.
        assertThrows(IllegalStateException::class.java) { WorkManager.getInstance(context) }

        // Second use: nothing of it is there.
        runUnder(WorkManagerTestRule()) {
            assertTrue("leftovers from the previous use: ${taggedWork()}", taggedWork().isEmpty())
        }
    }

    @Test
    fun aFailingTestStillLeavesNoWorkManagerBehind() {
        val failure = assertThrows(IllegalStateException::class.java) {
            runUnder(WorkManagerTestRule()) {
                // A worker is in flight when the test fails: the rule has to
                // stop it before the database it writes to goes away.
                enqueueTaggedWork(WorkManager.getInstance(context))
                throw IllegalStateException("the test failed")
            }
        }

        assertTrue("the test's own failure must surface", failure.message == "the test failed")
        assertEquals("nothing of the cleanup may be attached to it", 0, failure.suppressed.size)
        assertThrows(IllegalStateException::class.java) { WorkManager.getInstance(context) }
    }
}
