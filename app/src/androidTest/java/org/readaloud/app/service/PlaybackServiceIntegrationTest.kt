package org.readaloud.app.service

import android.app.ActivityManager
import android.app.NotificationManager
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
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.PlaybackPosition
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

    /** A second controller that never sends a command, so it only mirrors the session. */
    private var listener: MediaController? = null

    /**
     * The REAL session holder (a @Singleton in the test graph, same instance
     * the service uses): the R1 routes assert its lifecycle directly.
     */
    @Inject lateinit var sessionHolder: PlaybackSessionHolder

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

    private fun startService(bookId: String = "playbook", source: BookSource = BookSource.LIBRIVOX) {
        val intent = Intent(context, PlaybackService::class.java).apply {
            action = PlaybackService.ACTION_PLAY_BOOK
            putExtra(PlaybackService.EXTRA_BOOK_ID, bookId)
            putExtra(PlaybackService.EXTRA_SOURCE, source.name)
        }
        ContextCompat.startForegroundService(context, intent)
    }

    /**
     * Starts [bookId] and returns once the service has loaded THAT request
     * and the controller reports that queue.
     *
     * Why not `mediaItemCount > 0`: the service deliberately stays running
     * between tests (see [releaseController]), so the previous test's queue is
     * still loaded when the next test starts and that condition holds for the
     * stale queue. The start command is a system round trip (the service start
     * is delivered by the system, after the test has already posted its own
     * controller work), so under load it can land while the test is already
     * issuing player commands, and its `playWhenReady = true` then overrides a
     * pause the test just sent.
     *
     * Two concrete facts make the wait unambiguous:
     * - `playbackRepository.restoreFromContinue` is the LAST statement of
     *   `PlaybackService.loadAndPlay`, run after the queue is set and
     *   `playWhenReady` is made true. A new restore call proves the whole load
     *   finished, so nothing in the service writes to the player afterwards.
     *   That restore COUNT is what identifies the queue as THIS test's load:
     *   the media id cannot tell queues apart, because every LIBRIVOX test
     *   here builds a queue whose first item is also `playbook-ch1`.
     * - the media id is therefore only a shape check, and against the FIRST
     *   item, not the current one. The service starts playing the queue as
     *   soon as it is set up, so by the time the controller is connected the
     *   CURRENT item may already be the second chapter; the first item does
     *   not move.
     */
    private fun startQueue(
        bookId: String = "playbook",
        source: BookSource = BookSource.LIBRIVOX,
        firstChapterId: String = "playbook-ch1",
    ) {
        val repo = FakeHolder.playbackRepository
        val restoresBefore = repo.restoreCalls.size
        startService(bookId, source)
        waitUntil { repo.restoreCalls.size > restoresBefore }
        controller = connectController(context)
        try {
            // The service deliberately stays alive across the class, so it
            // keeps the speed the test before set: reset to 1x, or 2x left
            // behind by playPauseAndSpeed would run every later test's 3-second
            // track in half the time its comment (and its waits) assume.
            onMain { controller.setPlaybackSpeed(1f) }
            waitUntil { controller.playbackParameters.speed == 1f }
            waitUntil { controller.getMediaItemAt(0).mediaId == firstChapterId }
        } catch (t: Throwable) {
            releaseController()
            throw t
        }
    }

    /**
     * Plays the queue from its first chapter and waits until it is really
     * playing. The service starts playback as soon as the queue is set up,
     * so with the 3-second test tracks the queue may have ENDED by the time
     * the controller is connected; the seek replays it from a position this
     * test controls instead of racing that countdown.
     */
    private fun playFromTheStart() {
        onMain {
            controller.seekTo(0, 0)
            controller.prepare()
            controller.play()
        }
        waitUntil { controller.isPlaying }
    }

    /**
     * Waits until playback is really under way, pauses, and waits until the
     * SESSION reports the pause.
     *
     * Settled means the service has stopped touching the player (guaranteed by
     * [startQueue]) and the queue has been playing since: a `playWhenReady =
     * true` of the load cannot arrive after the pause and undo it.
     *
     * The controller that sends [MediaController.pause] mirrors its own command
     * optimistically: its `isPlaying` is false at once, whatever the player
     * does. The confirmation therefore comes from a second controller that
     * only listens and so shows exactly what the session last sent.
     */
    private fun pauseAndConfirmOnTheSession() {
        waitUntil { controller.playWhenReady && controller.isPlaying }
        onMain { controller.pause() }
        val listener = listener ?: connectController(context).also { listener = it }
        waitUntil { !listener.playWhenReady && !listener.isPlaying }
    }

    @Test
    fun queueLoadedFromRepository() {
        startQueue()
        try {
            assertEquals(2, onMain { controller.mediaItemCount })
            // Read the queue, not the current item: the service is already
            // playing it, so the current item depends on how long the
            // controller took to connect.
            assertEquals("playbook-ch1", onMain { controller.getMediaItemAt(0).mediaId })
            assertEquals(
                "Chapter One",
                onMain { controller.getMediaItemAt(0).mediaMetadata.title?.toString() },
            )
        } finally {
            releaseController()
        }
    }

    @Test
    fun playPauseAndSpeed() {
        startQueue()
        try {
            playFromTheStart()

            pauseAndConfirmOnTheSession()

            onMain { controller.setPlaybackSpeed(2f) }
            assertEquals(2f, onMain { controller.playbackParameters.speed }, 0.01f)
        } finally {
            // Put the player back to 1x even on failure: the service outlives
            // this test and would keep 2x for every test after it. (startQueue
            // also resets the speed; this is the test owning its own change.)
            runCatching { onMain { controller.setPlaybackSpeed(1f) } }
            releaseController()
        }
    }

    @Test
    fun autoAdvanceToNextChapter() {
        startQueue()
        try {
            playFromTheStart()

            // 3-second track: wait for natural end and auto-advance
            waitUntil(timeoutMs = 25_000) {
                controller.currentMediaItem?.mediaId == "playbook-ch2"
            }
            assertEquals("playbook-ch2", onMain { controller.currentMediaItem?.mediaId })

            // Position saving follows the transition: the save is for the
            // chapter playback moved INTO. (seekTo(0) above may have produced
            // an earlier save for chapter 1, so "any save" would prove little.)
            waitUntil(timeoutMs = 3000) { hasSaveForChapter("playbook-ch2") }
        } finally {
            releaseController()
        }
    }

    /**
     * Whether the service saved a position for [chapterId]. Reads [saveCalls]
     * by index: the service appends to it from the main thread while this
     * runs on the instrumentation thread, and an iterator would race that.
     */
    private fun hasSaveForChapter(chapterId: String): Boolean {
        val saves = FakeHolder.playbackRepository.saveCalls
        return (0 until saves.size).any { i -> saves[i].chapterId == chapterId }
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
        startQueue(bookId = "akbook", source = BookSource.AKNINGA, firstChapterId = "akbook-ch1")
        try {
            assertEquals(2, onMain { controller.mediaItemCount })
            playFromTheStart()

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
        startQueue()
        try {
            playFromTheStart()

            // Pause before seeking. A paused player cannot reach the target by
            // playing on, so the position read below can only come from the
            // seek. While playing from the start of a 3-second track, the
            // position reaches 1000ms by itself within a second: a wait for it
            // proves nothing, and a fixed sleep read too early or too late.
            pauseAndConfirmOnTheSession()
            val pausedAt = onMain { controller.currentPosition }
            assertTrue("precondition: paused before the 1000ms target, was $pausedAt", pausedAt < 1000)

            onMain { controller.seekTo(1000) }
            waitUntil { controller.currentPosition >= 1000 }
            val position = onMain { controller.currentPosition }
            assertTrue("expected position >= 1000ms, was $position", position >= 1000)

            // The seek took in the player, not only in the reported position:
            // playback resumes at the target and goes on from there.
            onMain { controller.play() }
            waitUntil {
                controller.currentMediaItem?.mediaId == "playbook-ch1" &&
                    controller.currentPosition >= 1200
            }
        } finally {
            releaseController()
        }
    }

    /**
     * R1 route (plan review finding 6): play-start restore at the single
     * choke point (design 4.4 bullet 1). A removed book played from ANY
     * surface is restored - here proven through the real service - and the
     * session holder is set when the queue is successfully built.
     */
    @Test
    fun playStartRestoresARemovedBook() {
        val repo = FakeHolder.playbackRepository
        runBlocking {
            repo.seedPosition(
                PlaybackPosition("playbook", BookSource.LIBRIVOX, "playbook-ch1", 1500, System.currentTimeMillis()),
            )
            repo.removeFromContinue("playbook", BookSource.LIBRIVOX)
        }
        val trashedBefore = runBlocking { repo.observeTrashed().first { it.isNotEmpty() } }
        assertTrue(trashedBefore.any { it.bookId == "playbook" })
        // Start from a clean holder so the assertion below proves loadAndPlay
        // set it (the service may still run from an earlier test).
        sessionHolder.clear()

        startQueue()
        try {
            // The restore fired once the queue was set up: the book is out of
            // the trash with its position intact.
            waitUntil(timeoutMs = 10_000) {
                runBlocking { repo.getPosition("playbook", BookSource.LIBRIVOX)?.removedAt } == null
            }
            assertTrue(repo.restoreCalls.contains("LIBRIVOX:playbook"))
            assertEquals(
                PlaybackSessionHolder.SessionBook("playbook", BookSource.LIBRIVOX),
                sessionHolder.current.value,
            )
        } finally {
            releaseController()
        }
    }

    /**
     * R1 route (design 4.4 bullet 3): removing the book that is playing right
     * now does not stop the session; the book sits in the trash with its
     * position still updating (live progress), and the saves that follow the
     * removal preserve the removal mark (the R0 invariant, modeled by the
     * fake's merge). Also proves the holder is set in loadAndPlay.
     */
    @Test
    fun removeWhilePlayingKeepsSessionAndSavesPreserveTheMark() {
        val repo = FakeHolder.playbackRepository
        val fileA = File(context.filesDir, "test-audio/test-a.mp3").absolutePath
        val fileB = File(context.filesDir, "test-audio/test-b.mp3").absolutePath
        // A longer queue (6 chapters over the two ~3s files) so the assertions
        // below never race the audio ending: the 2-chapter default queue gives
        // only ~6s of budget, which the connect/save latencies can exhaust.
        FakeHolder.bookRepository.detailsToReturn = BookDetails(
            book = Book(id = "playbook", source = BookSource.LIBRIVOX, title = "Playback Test", author = "Tester"),
            chapters = (1..6).map { i ->
                Chapter(
                    id = "playbook-ch$i", "playbook", BookSource.LIBRIVOX, i, "Chapter $i",
                    "file://" + (if (i % 2 == 1) fileA else fileB), 3000,
                )
            },
        )
        sessionHolder.clear()
        startQueue()
        // startQueue waited for THIS test's loadAndPlay to finish (its
        // restore call), so the holder asserted below was set by it. (The test
        // graph pins the holder to FakeHolder's global instance - see
        // FakeRepositoryModule - so the test and the long-lived service share
        // ONE holder even though Hilt creates a test component per test
        // method.)
        try {
            playFromTheStart()

            // Wait for the first save so the position row exists to be removed.
            waitUntil(timeoutMs = 15_000) { repo.saveCalls.isNotEmpty() }
            val savedBeforeRemoval = runBlocking {
                val stored = repo.getPosition("playbook", BookSource.LIBRIVOX)
                assertNotNull(stored)
                repo.removeFromContinue("playbook", BookSource.LIBRIVOX)
                stored!!
            }
            val savesAtRemoval = repo.saveCalls.size

            // The session continues: the queue is intact and playback runs on.
            assertEquals(6, onMain { controller.mediaItemCount })
            assertTrue("removal must not stop playback", onMain { controller.isPlaying })
            // Removal does not touch the session identity.
            assertEquals(
                PlaybackSessionHolder.SessionBook("playbook", BookSource.LIBRIVOX),
                sessionHolder.current.value,
            )

            // A save after the removal (periodic or transition/ended): the mark
            // survives and the row keeps being updated - live progress in the
            // trash (every save stamps a fresh updatedAt).
            waitUntil(timeoutMs = 15_000) { repo.saveCalls.size > savesAtRemoval }
            val stored = runBlocking {
                val after = repo.getPosition("playbook", BookSource.LIBRIVOX)
                assertNotNull(after)
                assertNotNull("the save preserved the removal mark", after!!.removedAt)
                after
            }
            assertTrue(
                "the trash progress is live: expected updatedAt > ${savedBeforeRemoval.updatedAt}," +
                    " was ${stored.updatedAt}",
                stored.updatedAt > savedBeforeRemoval.updatedAt,
            )
            val trashed = runBlocking { repo.observeTrashed().first { it.isNotEmpty() } }
            assertTrue(trashed.any { it.bookId == "playbook" && it.removedAt != null })
        } finally {
            releaseController()
        }
    }

    /**
     * Releases only the controller. The service is deliberately left running
     * between tests: stopping it per-test races with the next test's startService
     * (stopSelf is async - a PLAY_BOOK arriving between stopSelf and onDestroy
     * leaves the controller attached to a dying session with an empty queue).
     * Each test's [startQueue] reloads the queue via loadAndPlay, which is
     * idempotent for the same fake book, and waits for that reload before it
     * touches the player. The service is stopped once after the whole class in
     * [tearDownClass].
     */
    private fun releaseController() {
        runCatching { onMain { controller.release() } }
        listener?.let { runCatching { onMain { it.release() } } }
        listener = null
    }

    companion object {
        private var appContextForTearDown: Context? = null
        private val mainHandler = Handler(Looper.getMainLooper())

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

        /**
         * Builds the controller ON the main thread (so the controller's handler
         * thread is main) and waits for the connection from this thread.
         */
        private fun connectController(context: Context): MediaController {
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

        /**
         * Stops the service once the whole class is done. This runs outside every
         * test, so nothing here may create the service: with no test running there
         * is no Hilt component, and a service created now fails its injection,
         * which kills the process.
         *
         * The stop also has to be timed against Media3. Media3 answers a player
         * change by re-asserting the foreground service: its notification update
         * calls startForegroundService() on the service. An update still in flight
         * when the service has been stopped starts a NEW instance. So the player
         * is first left paused and Media3's update for that pause is awaited
         * ([pauseAndLetMedia3Settle]); the service's ACTION_STOP handler then
         * withdraws the grace period, so nothing re-asserts the service after it.
         */
        @JvmStatic
        @org.junit.AfterClass
        fun tearDownClass() {
            val context = appContextForTearDown ?: return
            appContextForTearDown = null
            if (!serviceIsRunning(context)) return
            runCatching {
                val controller = connectController(context)
                try {
                    pauseAndLetMedia3Settle(context, controller)
                } finally {
                    runCatching { onMain { controller.release() } }
                }
            }
            val stopIntent = Intent(context, PlaybackService::class.java).apply {
                action = PlaybackService.ACTION_STOP
            }
            context.startService(stopIntent)
            context.stopService(stopIntent)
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
                .any { it.service.className == PlaybackService::class.java.name }
    }
}