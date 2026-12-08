package org.readaloud.app.data.notifications

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule

/**
 * The digest schedule (H22, F8.1) under the F0.3 WorkManager rule:
 * - a cold start enqueues only the selected cadence, waits out the current
 *   period before the first run (a seeded eligible event proves nothing
 *   fires immediately), and never runs inside the enqueue;
 * - an already-scheduled job survives a cold start unchanged (KEEP, no
 *   period reset);
 * - a cadence change cancels the old cadence's unique work and enqueues the
 *   new one;
 * - a reschedule whose cadence did not change (the notifications toggle)
 *   leaves the scheduled work alone.
 *
 * The scheduler exposes [UpdateDigestScheduler.applyNow] and awaits the
 * WorkManager operations, so every assertion here is synchronous: no
 * polling, no timing windows. Stale scheduler coroutines from an earlier
 * test cannot reach this test - [FakeHolder.reset] cancels and joins the
 * scheduler scope before each test method.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class UpdateDigestSchedulerTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    /**
     * Review follow-up (a): the fakes reset BEFORE the WorkManager rule
     * installs its fresh instance. Rules run their statements outermost
     * first (lowest order first), and `@Before` runs inside them all - so a
     * plain `@Before` reset ran AFTER the install and left a millisecond
     * window in which a reschedule coroutine left over from an earlier class
     * could land in this test's fresh WorkManager. This rule cancels and
     * joins that scope first; nothing stale can survive into the install.
     */
    @get:Rule(order = 1)
    val resetBeforeWorkManager: org.junit.rules.TestRule =
        org.junit.rules.TestRule { base, _ ->
            object : org.junit.runners.model.Statement() {
                override fun evaluate() {
                    FakeHolder.reset()
                    base.evaluate()
                }
            }
        }

    @get:Rule(order = 2)
    val workManagerRule = WorkManagerTestRule()

    @Inject
    @dagger.hilt.android.qualifiers.ApplicationContext
    lateinit var context: Context

    private lateinit var workManager: WorkManager

    private val dayMs = TimeUnit.DAYS.toMillis(1)

    @Before
    fun setUp() {
        hiltRule.inject()
        workManager = WorkManager.getInstance(context)
    }

    /** A fresh scheduler stands in for a fresh process (a "cold start"). */
    private fun newScheduler(): UpdateDigestScheduler =
        UpdateDigestScheduler(context, FakeHolder.settingsRepository, FakeHolder.digestSchedulerScope)

    /** The synchronous apply: asserts run against the settled schedule. */
    private fun applySync(scheduler: UpdateDigestScheduler) {
        runBlocking { scheduler.applyNow() }
    }

    private fun setSettings(digest: UpdateDigest, notifications: Boolean = true) {
        FakeHolder.settingsRepository.state.value =
            AppSettings(updateDigest = digest, updateNotificationsEnabled = notifications)
    }

    /** An unseen event: if the schedule fired, the digest would post it. */
    private fun seedUnseenEvent() {
        runBlocking {
            FakeHolder.updateRepository.recordIfAbsent(
                UpdateEvent(
                    id = "LIBRIVOX:b1:AUTHOR",
                    bookSource = BookSource.LIBRIVOX,
                    bookId = "b1",
                    title = "New Book",
                    author = "Author A",
                    reasonType = FollowEntityType.AUTHOR,
                    reasonLabel = "Author A",
                    createdAt = System.currentTimeMillis(),
                    seen = false,
                    dismissed = false,
                ),
            )
        }
    }

    private fun uniqueWork(digest: UpdateDigest): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork(UpdateDigestScheduler.uniqueName(digest)).get()

    @Test
    fun coldStartEnqueuesTheCadenceWithoutRunningIt() {
        seedUnseenEvent()
        val marker = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)
        FakeHolder.settingsRepository.lastDigestAt = marker
        setSettings(UpdateDigest.DAILY)

        applySync(newScheduler())

        val info = uniqueWork(UpdateDigest.DAILY).single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        // The seeded event is still unseen: nothing ran on the cold start.
        assertEquals(marker, FakeHolder.settingsRepository.lastDigestAt)
        // The first run waits out the rest of the delivery period: the
        // enqueue's initial delay pushes it past the marker's day.
        assertTrue(
            "first run too early: ${info.nextScheduleTimeMillis} < ${marker + dayMs}",
            info.nextScheduleTimeMillis >= marker + dayMs,
        )
        // No job was created for the other cadences.
        assertTrue(uniqueWork(UpdateDigest.WEEKLY).isEmpty())
        assertTrue(uniqueWork(UpdateDigest.OFF).isEmpty())
    }

    @Test
    fun freshInstallWithNoDeliveryWaitsAFullPeriod() {
        val before = System.currentTimeMillis()
        setSettings(UpdateDigest.DAILY)

        applySync(newScheduler())

        val info = uniqueWork(UpdateDigest.DAILY).single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertNull(FakeHolder.settingsRepository.lastDigestAt)
        assertTrue(
            "first run too early: ${info.nextScheduleTimeMillis} < ${before + dayMs}",
            info.nextScheduleTimeMillis >= before + dayMs,
        )
    }

    @Test
    fun coldStartKeepsTheScheduledJobInsteadOfResettingIt() {
        setSettings(UpdateDigest.DAILY)
        applySync(newScheduler())
        val before = uniqueWork(UpdateDigest.DAILY).single()

        // A new process applies the unchanged setting: the scheduled job must
        // keep its identity (KEEP), not be cancelled and re-enqueued.
        applySync(newScheduler())
        val after = uniqueWork(UpdateDigest.DAILY).single()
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
        applySync(newScheduler())

        setSettings(UpdateDigest.WEEKLY)
        applySync(newScheduler())
        val weekly = uniqueWork(UpdateDigest.WEEKLY).single()
        assertEquals(WorkInfo.State.ENQUEUED, weekly.state)
        assertEquals(
            "the old cadence's unique work is cancelled, not left scheduled",
            WorkInfo.State.CANCELLED,
            uniqueWork(UpdateDigest.DAILY).single().state,
        )
    }

    @Test
    fun toggleWithoutCadenceChangeLeavesTheWorkAlone() {
        setSettings(UpdateDigest.DAILY)
        applySync(newScheduler())
        val scheduled = uniqueWork(UpdateDigest.DAILY).single()

        // The notifications toggle runs reschedule() with the cadence
        // unchanged: the job keeps its id through off and on.
        setSettings(UpdateDigest.DAILY, notifications = false)
        applySync(newScheduler())
        val toggledOff = uniqueWork(UpdateDigest.DAILY).single()
        assertEquals(
            "the work was replaced by a notifications-only reschedule",
            scheduled.id,
            toggledOff.id,
        )
        assertEquals(WorkInfo.State.ENQUEUED, toggledOff.state)

        setSettings(UpdateDigest.DAILY, notifications = true)
        applySync(newScheduler())
        val toggledOn = uniqueWork(UpdateDigest.DAILY).single()
        assertEquals(scheduled.id, toggledOn.id)
        assertEquals(WorkInfo.State.ENQUEUED, toggledOn.state)
    }
}
