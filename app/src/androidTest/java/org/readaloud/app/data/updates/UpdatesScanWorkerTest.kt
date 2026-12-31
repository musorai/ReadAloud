// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.updates

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateDigest
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.HiltWorkerFactoryEntryPoint
import org.readaloud.app.testing.WorkManagerTestRule

/**
 * F8.9 for [UpdatesScanWorker] (review remediation F8.6/M42, review round
 * major 6): the worker maps a thrown scan to RETRY, and posts the summary
 * notification ONLY for the events the scan just created, filtered by the
 * mute rules and gated by the master switch and the digest cadence - an old
 * unseen event never triggers a post. The pure decision is pinned JVM-side in
 * `UpdateNotificationRulesTest`; this test guards the wiring: Hilt-built
 * worker, real scan, real notifier (the notification is observed through the
 * platform NotificationManager with POST_NOTIFICATIONS granted).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class UpdatesScanWorkerTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val notificationManager: NotificationManager
        get() = context.getSystemService(NotificationManager::class.java)

    /**
     * Review isolation fix: only notifications THIS test posted count.
     * [UpdateNotifier] posts every updates summary under the same fixed
     * [UpdateNotifier.NOTIFICATION_ID] on the same channel (the scan worker
     * and the digest worker share it), and NotificationManager.cancelAll()
     * is asynchronous - so a summary still active from earlier work (a
     * scan/digest worker of an earlier test class, or one the cancel has
     * not yet removed) must never be counted. Captured in [setUp] before
     * the cancel, so anything posted before this test started is older.
     */
    private var testStartedAt = 0L

    /** The scan's summary notifications posted by this test (0 or 1). */
    private val postedSummaries: Int
        get() = notificationManager.activeNotifications.count {
            it.notification.channelId == org.readaloud.app.data.notifications.UpdateNotifier.CHANNEL_ID &&
                it.id == org.readaloud.app.data.notifications.UpdateNotifier.NOTIFICATION_ID &&
                it.tag == null &&
                it.postTime >= testStartedAt
        }

    @Before
    fun setUp() {
        // The start time goes down BEFORE the cancel: a summary posted any
        // time before this test began is older and never counted.
        testStartedAt = System.currentTimeMillis()
        // Clear the throw hook BEFORE reset(): reset() itself calls
        // updateData, which would blow up on a flag left by an earlier test.
        FakeHolder.updatesDataStore.failUpdateData = null
        FakeHolder.reset()
        notificationManager.cancelAll()
        waitUntilChannelClear()
        if (Build.VERSION.SDK_INT >= 33) {
            // The notifier posts nothing without the runtime permission;
            // grant it so the tests can observe what the worker posted.
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName,
                android.Manifest.permission.POST_NOTIFICATIONS,
            )
        }
    }

    /**
     * NotificationManager.cancelAll() is asynchronous: a bounded poll until
     * no notification on the updates channel is active, so a summary left by
     * earlier work is really gone before this test's assertions run.
     * Whatever survives the budget is older than [testStartedAt] and is
     * excluded by the post-time filter anyway.
     */
    private fun waitUntilChannelClear() {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val active = notificationManager.activeNotifications.count {
                it.notification.channelId == org.readaloud.app.data.notifications.UpdateNotifier.CHANNEL_ID
            }
            if (active == 0) return
            Thread.sleep(100)
        }
    }

    @After
    fun tearDown() {
        // The hook resets itself after one throw; belt and braces for a test
        // that fails before consuming it.
        FakeHolder.updatesDataStore.failUpdateData = null
        notificationManager.cancelAll()
    }

    /** Builds the @HiltWorker with the test component's factory and runs it. */
    private fun runWorker(): ListenableWorker.Result = runBlocking {
        val factory = EntryPointAccessors
            .fromApplication(context, HiltWorkerFactoryEntryPoint::class.java)
            .workerFactory()
        val worker = TestListenableWorkerBuilder<UpdatesScanWorker>(context)
            .setWorkerFactory(factory)
            .build()
        (worker as CoroutineWorker).doWork()
    }

    private suspend fun enableNotifications(digest: UpdateDigest = UpdateDigest.OFF) {
        FakeHolder.settingsRepository.setUpdateNotificationsEnabled(true)
        FakeHolder.settingsRepository.setUpdateDigest(digest)
    }

    /** First scan recorded the LibriVox window; b2 arrives afterwards. */
    private fun prepareScanThatCreatesAnEvent() {
        runBlocking {
            FakeHolder.settingsRepository.setEnabledSources(listOf("LIBRIVOX"))
            FakeHolder.followRepository.follow(
                FollowEntityType.AUTHOR, BookSource.LIBRIVOX, "Author A", "Author A",
            )
            FakeHolder.bookRepository.books.clear()
            FakeHolder.bookRepository.books.add(
                Book(id = "b1", source = BookSource.LIBRIVOX, title = "Book b1", author = "Author A"),
            )
            val scanner = UpdateScanner(
                FakeHolder.bookRepository,
                FakeHolder.followRepository,
                FakeHolder.updateRepository,
                FakeHolder.settingsRepository,
                org.readaloud.app.data.repository.UnifiedDiscoveryRepository(
                    FakeHolder.bookRepository,
                    FakeHolder.entitySearchRepository,
                    FakeHolder.settingsRepository,
                    object : org.readaloud.app.data.remote.NetworkMonitor {
                        override val isOnline = kotlinx.coroutines.flow.flowOf(true)
                        override val isOnWifiFlow = kotlinx.coroutines.flow.flowOf(true)
                        override fun isCurrentlyOnline(): Boolean = true
                        override fun isOnWifi(): Boolean = true
                    },
                    FakeHolder.playbackRepository,
                ),
                FakeHolder.trackedWorkRepository,
                FakeHolder.database.scanSeenDao(),
                FakeHolder.updatesDataStore,
            )
            scanner.scan()
            FakeHolder.bookRepository.books.add(
                Book(id = "b2", source = BookSource.LIBRIVOX, title = "Book b2", author = "Author A"),
            )
        }
    }

    @Test
    fun aCreatedEventIsNotifiedWhenDigestIsOff() {
        prepareScanThatCreatesAnEvent()
        runBlocking { enableNotifications() }

        val result = runWorker()

        assertTrue(result is ListenableWorker.Result.Success)
        // The scan created LIBRIVOX:b2:AUTHOR and the summary is out.
        assertEquals(
            listOf("LIBRIVOX:b2:AUTHOR"),
            FakeHolder.updateRepository.events.value.map { it.id },
        )
        assertEquals(1, postedSummaries)
    }

    @Test
    fun aMutedTypeIsNotNotified() {
        prepareScanThatCreatesAnEvent()
        runBlocking {
            enableNotifications()
            FakeHolder.settingsRepository.setMutedUpdateTypes(listOf("AUTHOR"))
        }

        val result = runWorker()

        assertTrue(result is ListenableWorker.Result.Success)
        // The feed keeps the muted event; the notification does not carry it.
        assertEquals(1, FakeHolder.updateRepository.events.value.size)
        assertEquals(0, postedSummaries)
    }

    @Test
    fun aDigestCadenceStaysSilentOnScan() {
        prepareScanThatCreatesAnEvent()
        runBlocking { enableNotifications(digest = UpdateDigest.DAILY) }

        val result = runWorker()

        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(1, FakeHolder.updateRepository.events.value.size)
        assertEquals(0, postedSummaries)
    }

    @Test
    fun theMasterSwitchOffMeansSilence() {
        prepareScanThatCreatesAnEvent()
        runBlocking { FakeHolder.settingsRepository.setUpdateNotificationsEnabled(false) }

        val result = runWorker()

        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(0, postedSummaries)
    }

    @Test
    fun anOldUnseenEventNeverPosts() {
        // The M42 regression: an event from an earlier scan sits unseen in
        // the feed. This scan creates NOTHING, so nothing may post.
        runBlocking {
            enableNotifications()
            FakeHolder.updateRepository.recordIfAbsent(
                UpdateEvent(
                    id = "LIBRIVOX:b1:AUTHOR",
                    bookSource = BookSource.LIBRIVOX,
                    bookId = "b1",
                    title = "Old News",
                    author = "Author A",
                    reasonType = FollowEntityType.AUTHOR,
                    reasonLabel = "Author A",
                    createdAt = System.currentTimeMillis() - 86_400_000,
                    seen = false,
                    dismissed = false,
                ),
            )
            FakeHolder.settingsRepository.setEnabledSources(listOf("LIBRIVOX"))
        }

        val result = runWorker()

        assertTrue(result is ListenableWorker.Result.Success)
        assertTrue(!FakeHolder.updateRepository.events.value.single().seen)
        assertEquals(0, postedSummaries)
    }

    @Test
    fun aThrownScanRetriesAndPostsNothing() {
        // A scan whose machinery fails (here: the updates store) maps to
        // RETRY - the worker's contract with WorkManager's backoff - and no
        // notification goes out. The follow makes the scan reach the store
        // (otherwise it returns before doing anything).
        runBlocking {
            FakeHolder.settingsRepository.setEnabledSources(listOf("LIBRIVOX"))
            FakeHolder.followRepository.follow(
                FollowEntityType.AUTHOR, BookSource.LIBRIVOX, "a1", "Author A",
            )
            enableNotifications()
            FakeHolder.updatesDataStore.failUpdateData = IOException("store broken")
        }

        val result = runWorker()

        assertTrue(
            "expected RETRY, got: $result",
            result is ListenableWorker.Result.Retry,
        )
        assertEquals(0, postedSummaries)
    }

    // --- F9.3 (M50, D8): search cache pruning rides the periodic scan ---

    private fun searchCacheDao() = FakeHolder.database.searchCacheDao()

    @Test
    fun expiredSearchCacheRowsArePrunedAndFreshOnesStay() {
        val now = System.currentTimeMillis()
        val expiredKey = "LIBRIVOX:expired:0"
        val freshKey = "LIBRIVOX:fresh:0"
        runBlocking {
            searchCacheDao().upsert(
                org.readaloud.app.data.local.db.entity.SearchCacheEntity(
                    key = expiredKey,
                    source = "LIBRIVOX",
                    query = "expired",
                    resultsJson = "[]",
                    cachedAt = now - 25L * 60 * 60 * 1000, // past the one-day retention
                ),
            )
            searchCacheDao().upsert(
                org.readaloud.app.data.local.db.entity.SearchCacheEntity(
                    key = freshKey,
                    source = "LIBRIVOX",
                    query = "fresh",
                    resultsJson = "[]",
                    cachedAt = now,
                ),
            )
        }

        val result = runWorker()

        assertTrue(result is ListenableWorker.Result.Success)
        runBlocking {
            assertNull("the expired row is gone", searchCacheDao().getAny(expiredKey))
            assertNotNull("the fresh row stays", searchCacheDao().getAny(freshKey))
        }
    }

    @Test
    fun aPruningFailureDoesNotFailTheScan() {
        // The pruning runs behind catching {} and logs: a failure (here a
        // throwing DAO swapped into the test graph) leaves the SUCCESSFUL
        // scan's result untouched - never RETRY, never Error.
        runBlocking {
            val real = searchCacheDao()
            FakeHolder.searchCacheDaoOverride =
                object : org.readaloud.app.data.local.db.dao.SearchCacheDao by real {
                    override suspend fun deleteExpired(maxAge: Long) {
                        throw IOException("pruner broken")
                    }
                }
            searchCacheDao().upsert(
                org.readaloud.app.data.local.db.entity.SearchCacheEntity(
                    key = "LIBRIVOX:keep:0",
                    source = "LIBRIVOX",
                    query = "kept",
                    resultsJson = "[]",
                    cachedAt = System.currentTimeMillis() - 48L * 60 * 60 * 1000,
                ),
            )
        }

        val result = runWorker()

        assertTrue(
            "expected Success despite the pruning failure, got: $result",
            result is ListenableWorker.Result.Success,
        )
        // The row the broken pruner could not delete stays (no partial state).
        runBlocking {
            assertNotNull(searchCacheDao().getAny("LIBRIVOX:keep:0"))
        }
    }
}
