// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.notifications

import android.content.Context
import android.os.Build
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.readaloud.app.testing.FakeHolderResetRule
import org.readaloud.app.testing.WorkManagerTestRule
import org.readaloud.app.testing.awaitFinishedWork

/**
 * The digest worker's `lastDigestAt` guard (H22, F8.1) under the F0.3
 * WorkManager rule: a run inside the cadence period succeeds without
 * posting, a run past the period posts AND records the delivery - and the
 * marker advances only when the notification really went out (review, M49):
 * with the permission decision denied a due, eligible run leaves the marker
 * untouched.
 *
 * The permission decision is the [FakeHolder.notificationPermission] seam
 * (F8.1 review): tests flip it directly and never revoke the device's
 * runtime permission - revoking a granted permission kills the app process,
 * which takes the in-process instrumentation down with it. The device
 * permission is only ever GRANTED here, so the real notify in the
 * delivery test is a real one.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class UpdatesDigestWorkerTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    /**
     * The fakes reset BEFORE the WorkManager rule installs its fresh
     * instance (same review follow-up as UpdateDigestSchedulerTest) - see
     * [FakeHolderResetRule].
     */
    @get:Rule(order = 1)
    val resetBeforeWorkManager = FakeHolderResetRule()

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

    /**
     * Review follow-up (d): the notification-dependent tests change the
     * delivery's permission decision through the [FakeHolder] seam. The fake
     * resets to the postable default after every test (and
     * [FakeHolder.reset] covers it before the next one), so no later test in
     * this process inherits a deny that is unrelated to it. Nothing here
     * ever touches the device's runtime permission beyond a grant - a
     * revoke would kill the app process (F8.1 review).
     */
    @After
    fun restoreNotificationPermission() {
        FakeHolder.notificationPermission.reset()
    }

    /**
     * Grants the runtime permission on API 33+ only, where POST_NOTIFICATIONS
     * is a runtime decision at all; below 33 the install-time permission is
     * always granted and notifications post freely, while a grant attempt
     * would throw `SecurityException: Error granting runtime permission` -
     * the same root cause that fails `GrantPermissionRule` classes there,
     * and why the two permission-dependent tests skipped on API 29 (D01).
     * Never revokes it (on API 33+ revoking a GRANTED permission makes the
     * system kill the app process, which takes the in-process
     * instrumentation down with it - F8.1 review). Denial is simulated
     * through [FakeHolder.notificationPermission].
     */
    private fun grantPostNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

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

    private fun runDigestWorker() {
        val request = OneTimeWorkRequestBuilder<UpdatesDigestWorker>().build()
        workManager.enqueue(request).result.get()
        workManager.awaitFinishedWork(request.id)
    }

    @Test
    fun skipsARunInsideTheDailyPeriod() = runBlocking {
        seedUnseenEvent()
        FakeHolder.settingsRepository.state.value = AppSettings(
            updateNotificationsEnabled = true,
            updateDigest = UpdateDigest.DAILY,
        )
        val marker = System.currentTimeMillis() - dayMs / 2 // half a day ago
        FakeHolder.settingsRepository.lastDigestAt = marker

        runDigestWorker()
        assertEquals(
            "inside the period the worker skips and never advances the marker",
            marker,
            FakeHolder.settingsRepository.lastDigestAt,
        )
    }

    @Test
    fun postsAndRecordsWhenTheDailyPeriodElapsed() {
        // The real notification really goes out: the device permission is
        // granted and the seam allows posting (the reset default).
        grantPostNotifications()
        FakeHolder.notificationPermission.allowed = true
        seedUnseenEvent()
        FakeHolder.settingsRepository.state.value = AppSettings(
            updateNotificationsEnabled = true,
            updateDigest = UpdateDigest.DAILY,
        )
        val before = System.currentTimeMillis() - 2 * dayMs
        FakeHolder.settingsRepository.lastDigestAt = before

        runDigestWorker()
        val recorded = FakeHolder.settingsRepository.lastDigestAt
        assertTrue(
            "the delivered digest recorded its time (got $recorded)",
            recorded != null && recorded > before && recorded <= System.currentTimeMillis(),
        )
    }

    /**
     * M49: the marker advances only when the notification really went out.
     * With the permission decision denied, a due, eligible run leaves the
     * marker untouched. The deny is set on the [FakeHolder] seam (F8.1
     * review) - the device's runtime permission stays granted (earlier
     * classes grant it), and no test ever revokes it: the system kills an
     * app process whose granted permission is revoked.
     */
    @Test
    fun deniedPermissionPostsNothingAndDoesNotRecord() {
        grantPostNotifications()
        FakeHolder.notificationPermission.allowed = false
        seedUnseenEvent()
        FakeHolder.settingsRepository.state.value = AppSettings(
            updateNotificationsEnabled = true,
            updateDigest = UpdateDigest.DAILY,
        )
        val marker = System.currentTimeMillis() - 2 * dayMs
        FakeHolder.settingsRepository.lastDigestAt = marker

        runDigestWorker()
        assertEquals(
            "a denied permission must not advance the delivery marker",
            marker,
            FakeHolder.settingsRepository.lastDigestAt,
        )
    }

    @Test
    fun weeklyPeriodStillBlocksAfterTwoDays() = runBlocking {
        seedUnseenEvent()
        FakeHolder.settingsRepository.state.value = AppSettings(
            updateNotificationsEnabled = true,
            updateDigest = UpdateDigest.WEEKLY,
        )
        val marker = System.currentTimeMillis() - 2 * dayMs // far inside a week
        FakeHolder.settingsRepository.lastDigestAt = marker

        runDigestWorker()
        assertEquals(marker, FakeHolder.settingsRepository.lastDigestAt)
    }

    @Test
    fun disabledNotificationsNeverRecordADelivery() = runBlocking {
        seedUnseenEvent()
        FakeHolder.settingsRepository.state.value = AppSettings(
            updateNotificationsEnabled = false,
            updateDigest = UpdateDigest.DAILY,
        )
        val marker = System.currentTimeMillis() - 2 * dayMs
        FakeHolder.settingsRepository.lastDigestAt = marker

        runDigestWorker()
        assertEquals(
            "nothing delivered: the marker stays untouched",
            marker,
            FakeHolder.settingsRepository.lastDigestAt,
        )
    }
}
