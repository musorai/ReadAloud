package org.readaloud.app.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.testing.FakeHolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Integration test of the REAL playback pipeline (plan Phase 7, system rows):
 * PlaybackService + ExoPlayer + MediaController against bundled test MP3s
 * served from file:// URLs. This is the closest automated equivalent of the
 * notification/lock-screen media key rows (those route through the same
 * MediaSession; see docs/e2e-testing.md manual register for hardware tests).
 *
 * MediaController must be touched from the thread that created it (main);
 * every controller operation therefore goes through [onMain], which posts to
 * the main looper and blocks the instrumentation thread on a latch (the main
 * thread stays free to process player events).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class PlaybackServiceIntegrationTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    /** The foreground service posts a media notification; grant it for the realistic path. */
    @get:Rule
    val notificationPermission = androidx.test.rule.GrantPermissionRule.grant(
        android.Manifest.permission.POST_NOTIFICATIONS
    )

    private lateinit var context: Context
    private lateinit var controller: MediaController
    private val mainHandler = Handler(Looper.getMainLooper())

    @Before
    fun setup() {
        hiltRule.inject()
        context = ApplicationProvider.getApplicationContext()
        appContextForTearDown = context
        FakeHolder.reset()

        // Copy bundled test audio into app-private storage for file:// playback.
        // androidTest assets live in the INSTRUMENTATION apk, not the app apk.
        val instrumentationContext =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context
        val audioDir = File(context.filesDir, "test-audio")
        audioDir.mkdirs()
        copyAsset(instrumentationContext, "test-a.mp3", File(audioDir, "test-a.mp3"))
        copyAsset(instrumentationContext, "test-b.mp3", File(audioDir, "test-b.mp3"))

        val fileA = File(audioDir, "test-a.mp3").absolutePath
        val fileB = File(audioDir, "test-b.mp3").absolutePath

        FakeHolder.bookRepository.detailsToReturn = BookDetails(
            book = Book(
                id = "playbook",
                source = BookSource.LIBRIVOX,
                title = "Playback Test",
                author = "Tester",
            ),
            chapters = listOf(
                Chapter("playbook-ch1", "playbook", BookSource.LIBRIVOX, 1, "Chapter One", "file://$fileA", 3000),
                Chapter("playbook-ch2", "playbook", BookSource.LIBRIVOX, 2, "Chapter Two", "file://$fileB", 3000),
            ),
        )
    }

    private fun copyAsset(from: Context, name: String, target: File) {
        from.assets.open(name).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }

    /** Runs [block] on the main looper and blocks the caller until it completes. */
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        val latch = CountDownLatch(1)
        mainHandler.post {
            result = runCatching(block)
            latch.countDown()
        }
        check(latch.await(15, TimeUnit.SECONDS)) { "onMain timed out" }
        return result!!.getOrThrow()
    }

    private fun startService(bookId: String = "playbook", source: BookSource = BookSource.LIBRIVOX) {
        val intent = Intent(context, PlaybackService::class.java).apply {
            action = PlaybackService.ACTION_PLAY_BOOK
            putExtra(PlaybackService.EXTRA_BOOK_ID, bookId)
            putExtra(PlaybackService.EXTRA_SOURCE, source.name)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    /**
     * Builds the controller ON the main thread (so the controller's handler
     * thread is main) and waits for the connection from this thread.
     */
    private fun connectController(): MediaController {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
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

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (onMain(condition)) return
            Thread.sleep(100)
        }
        assertTrue("condition not met within ${timeoutMs}ms", onMain(condition))
    }

    @Test
    fun queueLoadedFromRepository() {
        startService()
        controller = connectController()
        try {
            waitUntil { controller.mediaItemCount > 0 }
            assertEquals(2, onMain { controller.mediaItemCount })
            assertEquals(
                "Chapter One",
                onMain { controller.currentMediaItem?.mediaMetadata?.title?.toString() },
            )
        } finally {
            releaseController()
        }
    }

    @Test
    fun playPauseAndSpeed() {
        startService()
        controller = connectController()
        try {
            waitUntil { controller.mediaItemCount > 0 }

            onMain {
                controller.prepare()
                controller.play()
            }
            waitUntil { controller.isPlaying }

            onMain { controller.pause() }
            waitUntil { !controller.isPlaying }

            onMain { controller.setPlaybackSpeed(2f) }
            assertEquals(2f, onMain { controller.playbackParameters.speed }, 0.01f)
        } finally {
            releaseController()
        }
    }

    @Test
    fun autoAdvanceToNextChapter() {
        startService()
        controller = connectController()
        try {
            waitUntil { controller.mediaItemCount > 0 }
            onMain {
                controller.prepare()
                controller.play()
            }
            waitUntil { controller.isPlaying }

            // 3-second track: wait for natural end and auto-advance
            waitUntil(timeoutMs = 25_000) {
                controller.currentMediaItem?.mediaId == "playbook-ch2"
            }
            assertEquals("playbook-ch2", onMain { controller.currentMediaItem?.mediaId })

            // Position saving should have fired on chapter transition
            waitUntil(timeoutMs = 3000) { FakeHolder.playbackRepository.saveCalls.isNotEmpty() }
        } finally {
            releaseController()
        }
    }

    /**
     * akniga delivers one MP3 per book with chapters as time offsets. Chapters must
     * be clipped to their range: playback ends at the CLIP end (auto-advance fires),
     * not at the file end. Without clipping, chapter 1 of a 26-chapter book plays
     * through all 13 hours and never advances.
     */
    @Test
    fun aknigaOffsetChaptersClipAtRangeEndsAndAutoAdvance() {
        val fileA = File(context.filesDir, "test-audio/test-a.mp3").absolutePath
        // Both chapters share the 3-second file; ch1 is clipped to 0..2000ms
        FakeHolder.bookRepository.detailsToReturn = BookDetails(
            book = Book(id = "akbook", source = BookSource.AKNINGA, title = "Ak Test", author = "Tester"),
            chapters = listOf(
                Chapter("akbook-ch1", "akbook", BookSource.AKNINGA, 1, "Ch1", "file://$fileA", 2000, 0),
                Chapter("akbook-ch2", "akbook", BookSource.AKNINGA, 2, "Ch2", "file://$fileA", 2000, 1000),
            ),
        )
        startService("akbook", BookSource.AKNINGA)
        controller = connectController()
        try {
            waitUntil { controller.mediaItemCount == 2 }
            onMain {
                controller.prepare()
                controller.play()
            }
            waitUntil { controller.isPlaying }

            // ch1's clip ends at 2s of the 3s file: auto-advance must fire there
            waitUntil(timeoutMs = 10_000) {
                controller.currentMediaItem?.mediaId == "akbook-ch2"
            }
            assertEquals("akbook-ch2", onMain { controller.currentMediaItem?.mediaId })

            // Duration reflects the clipped chapter range (~2000ms), not the whole
            // file (3000ms). ExoPlayer rounds by ~1ms in the ms/us conversion.
            val duration = onMain { controller.duration }
            assertTrue(
                "expected clipped duration ~2000ms, was $duration",
                duration in 1990L..2010L,
            )
        } finally {
            releaseController()
        }
    }

    @Test
    fun seekWithinChapter() {
        startService()
        controller = connectController()
        try {
            waitUntil { controller.mediaItemCount > 0 }
            onMain {
                controller.prepare()
                controller.play()
            }
            waitUntil { controller.isPlaying }

            onMain { controller.seekTo(1000) }
            Thread.sleep(500)
            val position = onMain { controller.currentPosition }
            assertTrue("expected position >= 1000ms, was $position", position >= 1000)
        } finally {
            releaseController()
        }
    }

    /**
     * Releases only the controller. The service is deliberately left running
     * between tests: stopping it per-test races with the next test's startService
     * (stopSelf is async - a PLAY_BOOK arriving between stopSelf and onDestroy
     * leaves the controller attached to a dying session with an empty queue).
     * Each test's startService reloads the queue via loadAndPlay, which is
     * idempotent for the same fake book. The service is stopped once after the
     * whole class in [tearDownClass].
     */
    private fun releaseController() {
        runCatching { onMain { controller.release() } }
    }

    companion object {
        private var appContextForTearDown: Context? = null

        @JvmStatic
        @org.junit.AfterClass
        fun tearDownClass() {
            appContextForTearDown?.let { ctx ->
                val stopIntent = Intent(ctx, PlaybackService::class.java).apply {
                    action = PlaybackService.ACTION_STOP
                }
                ctx.startService(stopIntent)
                ctx.stopService(stopIntent)
                appContextForTearDown = null
            }
        }
    }
}