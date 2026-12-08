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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import org.readaloud.app.testing.awaitFinishedWork

/**
 * The digest worker's `lastDigestAt` guard (H22, F8.1) under the F0.3
 * WorkManager rule: a run inside the cadence period succeeds without
 * posting, a run past the period posts AND records the delivery - and the
 * marker advances only when the notification really went out (review, M49):
 * with the permission revoked a due, eligible run leaves the marker
 * untouched.
 *
 * The permission state is set EXPLICITLY at the start of every
 * permission-dependent test through the instrumentation's UiAutomation, so
 * no outcome depends on test order or on another rule's grant persisting on
 * the device.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class UpdatesDigestWorkerTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @Inject
    @dagger.hilt.android.qualifiers.ApplicationContext
    lateinit var context: Context

    private lateinit var workManager: WorkManager

    private val dayMs = TimeUnit.DAYS.toMillis(1)

    @Before
    fun setUp() {
        hiltRule.inject()
        FakeHolder.reset()
        workManager = WorkManager.getInstance(context)
    }

    /** The runtime permission is a runtime decision on API 33+ only. */
    private fun assumePermissionIsRuntime() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    }

    private fun setPostNotificationsPermission(granted: Boolean) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        if (granted) {
            ui.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ui.revokeRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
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
        assumePermissionIsRuntime()
        setPostNotificationsPermission(granted = true)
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

    @Test
    fun deniedPermissionPostsNothingAndDoesNotRecord() {
        assumePermissionIsRuntime()
        setPostNotificationsPermission(granted = false)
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
