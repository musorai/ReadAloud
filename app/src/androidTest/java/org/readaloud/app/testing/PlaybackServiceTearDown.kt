// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch
import org.readaloud.app.service.sendStop

/**
 * Shared PlaybackService teardown for tests that start REAL playback (the
 * service integration test, the Home shelves resume test): stops the
 * long-lived foreground service WITH the Media3 settle dance, so its final
 * position save and notification re-assert land inside the owning test
 * class instead of inside some later class's fakes (a destroyed-service save
 * would pollute the next class's `saveCalls`, and an in-flight notification
 * update would start the service right back up).
 *
 * Must be called from @AfterClass (or any place outside a running test):
 * with no test running there is no Hilt component, so nothing here may
 * CREATE the service - stopping a service that is not running is a no-op.
 */
object PlaybackServiceTearDown {

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Runs [block] on the main looper and blocks the caller until it completes. */
    fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        val latch = CountDownLatch(1)
        mainHandler.post {
            result = runCatching(block)
            latch.countDown()
        }
        check(latch.await(15, TimeUnit.SECONDS)) { "onMain timed out" }
        return result!!.getOrThrow()
    }

    /**
     * Builds the controller ON the main thread (so the controller's handler
     * thread is main) and waits for the connection from this thread.
     */
    fun connectController(context: Context): MediaController {
        val token = SessionToken(context, ComponentName(context, org.readaloud.app.service.PlaybackService::class.java))
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<MediaController>(1)
        val error = arrayOfNulls<Throwable>(1)
        mainHandler.post {
            try {
                val future = MediaController.Builder(context, token).buildAsync()
                future.addListener(
                    {
                        try {
                            holder[0] = future.get()
                        } catch (t: Throwable) {
                            error[0] = t
                        }
                        latch.countDown()
                    },
                    { it.run() }, // immediate executor; future already resolved
                )
            } catch (t: Throwable) {
                error[0] = t
                latch.countDown()
            }
        }
        check(latch.await(20, TimeUnit.SECONDS)) { "controller connection timed out" }
        error[0]?.let { throw it }
        return holder[0] ?: throw IllegalStateException("controller is null")
    }

    /** Polls [condition] on the main thread until it holds or the timeout passes. */
    fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (onMain(condition)) return
            Thread.sleep(100)
        }
        org.junit.Assert.assertTrue("condition not met within ${timeoutMs}ms", onMain(condition))
    }

    /**
     * Stops the PlaybackService, once, the Media3-safe way:
     * - leaves the player paused with no player change pending (playback is
     *   restarted at the current chapter's start first, so no chapter
     *   transition is imminent; Media3's notification update for the pause
     *   is awaited - it offers Play and no longer Pause), then
     * - withdraws the grace period with ACTION_STOP and stops the service,
     *   so nothing re-asserts the foreground service afterwards.
     *
     * A service that is not running is left alone (and so never created).
     */
    fun stopAndSettle(context: Context) {
        if (!serviceIsRunning(context)) return
        runCatching {
            val controller = connectController(context)
            try {
                pauseAndLetMedia3Settle(context, controller)
                // F2: STOP travels as the session command (the ACTION_STOP
                // intent was removed with the F2 start-path rework); the send
                // must run on the controller's thread and must not park the
                // main looper, so it launches on Main and suspends.
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                        runCatching {
                            controller.sendStop()
                        }
                    }
                }
            } finally {
                runCatching { onMain { controller.release() } }
            }
        }
    }

    /**
     * Leaves the player paused with no player change pending. Playback is
     * restarted at the start of the current chapter first, so that no chapter
     * transition (another player change) is imminent and the pause is the last
     * change. The media notification offering Play and no longer Pause is the
     * end of Media3's update for it.
     */
    private fun pauseAndLetMedia3Settle(context: Context, controller: MediaController) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        onMain {
            controller.seekTo(controller.currentMediaItemIndex, 0)
            controller.prepare()
            controller.play()
        }
        waitUntil { controller.isPlaying }
        onMain { controller.pause() }
        waitUntil { mediaNotificationOffersPlay(context, notifications) }
    }

    private fun mediaNotificationOffersPlay(context: Context, notifications: NotificationManager): Boolean {
        val play = context.getString(androidx.media3.session.R.string.media3_controls_play_description)
        val pause = context.getString(androidx.media3.session.R.string.media3_controls_pause_description)
        return notifications.activeNotifications.any { posted ->
            val titles = posted.notification.actions?.map { it.title.toString() } ?: return@any false
            play in titles && pause !in titles
        }
    }

    /** Only the app's own services are listed; deprecated for everything else. */
    @Suppress("DEPRECATION")
    private fun serviceIsRunning(context: Context): Boolean =
        context.getSystemService(ActivityManager::class.java)
            .getRunningServices(Int.MAX_VALUE)
            .any { it.service.className == org.readaloud.app.service.PlaybackService::class.java.name }
}
