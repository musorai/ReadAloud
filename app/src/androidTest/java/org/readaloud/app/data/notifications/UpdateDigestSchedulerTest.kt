package org.readaloud.app.data.notifications

import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule

private const val POLL_MS = 20L

/**
 * The digest schedule (H22, F8.1) under the F0.3 WorkManager rule:
 * - a cold start enqueues only the selected cadence and never fires it
 *   immediately;
 * - an already-scheduled job survives a cold start unchanged (KEEP, no
 *   period reset - the old code cancelled every cadence first, restarting
 *   the clock on every app start);
 * - a cadence change cancels the old cadence's unique work and enqueues the
 *   new one;
 * - a reschedule whose cadence did not change (the notifications toggle)
 *   touches WorkManager not at all.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class UpdateDigestSchedulerTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @Inject
    @dagger.hilt.android.qualifiers.ApplicationContext
    lateinit var context: Context

    private lateinit var workManager: WorkManager

    @Before
    fun setUp() {
        hiltRule.inject()
        FakeHolder.reset()
        workManager = WorkManager.getInstance(context)
        // Drain: schedulers are process-lifetime singletons whose reschedule
        // coroutines can outlive their test (they run on Dispatchers.Default).
        // A stale apply that reads the just-reset OFF state would cancel every
        // cadence in THIS test's fresh work database before the test acts.
        // While no WorkManager delegate is installed those applies die caught;
        // the wait only closes the gap between rule install and test body.
        SystemClock.sleep(200)
    }

    /** A fresh scheduler stands in for a fresh process (a "cold start"). */
    private fun newScheduler(): UpdateDigestScheduler =
        UpdateDigestScheduler(context, FakeHolder.settingsRepository)

    private fun setSettings(digest: UpdateDigest, notifications: Boolean = true) {
        FakeHolder.settingsRepository.state.value =
            AppSettings(updateDigest = digest, updateNotificationsEnabled = notifications)
    }

    /** Waits (bounded) until the unique work exists and returns its infos. */
    private fun awaitWork(name: String, timeoutMs: Long = 5_000): List<WorkInfo> {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val infos = workManager.getWorkInfosForUniqueWork(name).get()
            if (infos.isNotEmpty()) return infos
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) {
                throw AssertionError("no work enqueued under $name within ${timeoutMs}ms")
            }
            SystemClock.sleep(POLL_MS)
        }
    }

    /** Fails when the work under [name] changes its id within [windowMs]. */
    private fun assertWorkIdStays(name: String, id: String, windowMs: Long = 1_000) {
        val deadline = SystemClock.elapsedRealtime() + windowMs
        while (true) {
            val infos = workManager.getWorkInfosForUniqueWork(name).get()
            val replaced = infos.firstOrNull { it.id.toString() != id }
            if (replaced != null) {
                throw AssertionError(
                    "the work under $name was replaced; expected $id, found " +
                        infos.joinToString { "${it.id}=${it.state}" },
                )
            }
            if (SystemClock.elapsedRealtime() >= deadline) return
            SystemClock.sleep(POLL_MS)
        }
    }

    @Test
    fun coldStartEnqueuesOnlyTheSelectedCadenceWithoutRunningIt() {
        setSettings(UpdateDigest.DAILY)
        newScheduler().reschedule()
        val infos = awaitWork(UpdateDigestScheduler.uniqueName(UpdateDigest.DAILY))
        assertEquals(
            "the digest must not fire on a cold start: enqueued, never attempted",
            WorkInfo.State.ENQUEUED,
            infos.single().state,
        )
        assertEquals(0, infos.single().runAttemptCount)
        assertEquals(null, FakeHolder.settingsRepository.lastDigestAt)
        // No job was created for the other cadences.
        assertTrue(
            workManager.getWorkInfosForUniqueWork(
                UpdateDigestScheduler.uniqueName(UpdateDigest.WEEKLY),
            ).get().isEmpty(),
        )
        assertTrue(
            workManager.getWorkInfosForUniqueWork(
                UpdateDigestScheduler.uniqueName(UpdateDigest.OFF),
            ).get().isEmpty(),
        )
    }

    @Test
    fun coldStartKeepsTheScheduledJobInsteadOfResettingIt() {
        setSettings(UpdateDigest.DAILY)
        newScheduler().reschedule()
        val before = awaitWork(UpdateDigestScheduler.uniqueName(UpdateDigest.DAILY)).single()

        // A new process applies the unchanged setting: the scheduled job must
        // keep its identity (KEEP), not be cancelled and re-enqueued.
        newScheduler().reschedule()
        val after = awaitWork(UpdateDigestScheduler.uniqueName(UpdateDigest.DAILY)).single()
        assertEquals(
            "the cold start reset the schedule: the job id changed",
            before.id,
            after.id,
        )
        assertEquals(WorkInfo.State.ENQUEUED, after.state)
    }

    @Test
    fun cadenceChangeCancelsTheOldJobAndEnqueuesTheNewOne() {
        setSettings(UpdateDigest.DAILY)
        newScheduler().reschedule()
        awaitWork(UpdateDigestScheduler.uniqueName(UpdateDigest.DAILY))

        setSettings(UpdateDigest.WEEKLY)
        newScheduler().reschedule()
        val weekly = awaitWork(UpdateDigestScheduler.uniqueName(UpdateDigest.WEEKLY)).single()
        assertEquals(WorkInfo.State.ENQUEUED, weekly.state)
        val daily = awaitWork(UpdateDigestScheduler.uniqueName(UpdateDigest.DAILY))
        assertEquals(
            "the old cadence's unique work is cancelled, not left scheduled",
            WorkInfo.State.CANCELLED,
            daily.single().state,
        )
    }

    @Test
    fun toggleWithoutCadenceChangeLeavesTheWorkAlone() {
        setSettings(UpdateDigest.DAILY)
        newScheduler().reschedule()
        val scheduled = awaitWork(UpdateDigestScheduler.uniqueName(UpdateDigest.DAILY)).single()

        // The notifications toggle runs reschedule() with the cadence
        // unchanged: the job keeps its id through off and on.
        setSettings(UpdateDigest.DAILY, notifications = false)
        newScheduler().reschedule()
        assertWorkIdStays(UpdateDigestScheduler.uniqueName(UpdateDigest.DAILY), scheduled.id.toString())

        setSettings(UpdateDigest.DAILY, notifications = true)
        newScheduler().reschedule()
        assertWorkIdStays(UpdateDigestScheduler.uniqueName(UpdateDigest.DAILY), scheduled.id.toString())
        val after = awaitWork(UpdateDigestScheduler.uniqueName(UpdateDigest.DAILY)).single()
        assertEquals(scheduled.id, after.id)
    }
}
