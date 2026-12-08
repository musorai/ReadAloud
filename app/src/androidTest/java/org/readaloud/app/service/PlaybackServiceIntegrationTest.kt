package org.readaloud.app.service

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.RoomBookCache
import org.readaloud.app.data.remote.NetworkMonitor
import org.readaloud.app.data.remote.librivox.LibriVoxApi
import org.readaloud.app.data.repository.BookRepositoryRouter
import org.readaloud.app.data.repository.LibriVoxBookRepository
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.service.PlaybackErrorHolder.Kind
import org.readaloud.app.testing.FakeHolder
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.serialization.json.Json
import retrofit2.Retrofit
import okhttp3.MediaType.Companion.toMediaType
import javax.inject.Inject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Integration test of the REAL playback pipeline (plan Phase 7, system rows;
 * review remediation plan F2.9): PlaybackService + ExoPlayer + MediaController
 * against bundled test MP3s (file://) and MockWebServer streams (http://).
 *
 * F2.4: the app-to-service channel is the custom PLAY_BOOK/STOP session
 * commands through the test's OWN connected controller - the intent actions
 * are gone. MediaController must be touched from the thread that created it
 * (main); controller operations go through [onMain], and the command SENDS go
 * through [sendPlayBook]/[sendStop] which launch (not block) on main, so the
 * session reply can never deadlock the looper.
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

    private fun audioDirFile(name: String): String =
        File(context.filesDir, "test-audio/$name").absolutePath

    /**
     * Sends PLAY_BOOK through the given controller (F2.4): launches on main
     * and suspends - it never BLOCKS the looper, so the session's reply (wherever
     * it is posted) can always be delivered.
     */
    private fun sendPlayBook(
        bookId: String = "playbook",
        source: BookSource = BookSource.LIBRIVOX,
        chapterId: String? = null,
        positionMs: Long = -1L,
        playWhenReady: Boolean = true,
        target: MediaController = controller,
    ) {
        sendScope.launch {
            catchingSend {
                target.sendPlayBook(bookId, source, chapterId, positionMs, playWhenReady)
            }
        }
    }

    private fun sendStop(target: MediaController = controller) {
        sendScope.launch {
            catchingSend { target.sendStop() }
        }
    }

    /**
     * Starts [bookId] and returns once the service has loaded THAT request
     * and the controller reports that queue.
     *
     * Why not `mediaItemCount > 0`: the service deliberately stays running
     * between tests (see [releaseController]), so the previous test's queue is
     * still loaded when the next test starts and that condition holds for the
     * stale queue. `playbackRepository.restoreFromContinue` is the LAST
     * statement of `PlaybackService.loadAndPlay`, run after the queue is set
     * and `playWhenReady` is made true. A new restore call proves the whole
     * load finished, so nothing in the service writes to the player
     * afterwards. That restore COUNT identifies the queue as THIS test's load:
     * the media id cannot tell queues apart, because every LIBRIVOX test here
     * builds a queue whose first item is also `playbook-ch1`. The media id is
     * therefore only a shape check, and against the FIRST item, not the
     * current one.
     */
    private fun startQueue(
        bookId: String = "playbook",
        source: BookSource = BookSource.LIBRIVOX,
        firstChapterId: String = "playbook-ch1",
        chapterId: String? = null,
        positionMs: Long = -1L,
    ) {
        val repo = FakeHolder.playbackRepository
        val restoresBefore = repo.restoreCalls.size
        // The command channel (F2.4): connect BEFORE the send so the request
        // has a controller to travel through. Connecting also binds the
        // service when it is not running.
        controller = connectController(context)
        try {
            // The service deliberately stays alive across the class, so it
            // keeps the speed the test before set: reset to 1x, or 2x left
            // behind by playPauseAndSpeed would run every later test's 3-second
            // track in half the time its comment (and its waits) assume.
            onMain { controller.setPlaybackSpeed(1f) }
            waitUntil { controller.playbackParameters.speed == 1f }
            sendPlayBook(bookId, source, chapterId, positionMs)
            waitUntil { repo.restoreCalls.size > restoresBefore }
            // The load finished (restore above); the queue may still be mid-
            // propagation to this controller, so guard the index access.
            waitUntil { controller.mediaItemCount > 0 &&
                controller.getMediaItemAt(0).mediaId == firstChapterId }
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

    /** Waits until the service has classified and published an error (F2.3). */
    private fun awaitPublishedError(timeoutMs: Long = 30_000): PlaybackErrorHolder.PlaybackError {
        waitUntil(timeoutMs) { FakeHolder.playbackErrorHolder.error.value != null }
        return FakeHolder.playbackErrorHolder.error.value!!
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
        val fileA = audioDirFile("test-a.mp3")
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
     * F2.9 resume request: PLAY_BOOK carries the chapter id and position;
     * the queue is built with `setMediaItems(items, index, position)` in one
     * call (F2.5) and playback starts at THAT chapter and position.
     */
    @Test
    fun resumeByChapterIdAndPosition() {
        startQueue(chapterId = "playbook-ch2", positionMs = 1000)
        try {
            waitUntil(timeoutMs = 15_000) {
                controller.currentMediaItem?.mediaId == "playbook-ch2" &&
                    controller.currentPosition >= 1000
            }
            assertEquals("playbook-ch2", onMain { controller.currentMediaItem?.mediaId })
            val position = onMain { controller.currentPosition }
            assertTrue("expected position >= 1000ms, was $position", position >= 1000)
            assertEquals(
                PlaybackSessionHolder.SessionBook("playbook", BookSource.LIBRIVOX),
                sessionHolder.current.value,
            )
        } finally {
            releaseController()
        }
    }

    /**
     * F2.3 (D7): a network-class error pauses WITHOUT moving the position and
     * publishes a retryable NETWORK error. No automatic skipping. Playback
     * starts from a WORKING file:// chapter at 1s and the NEXT item is dead:
     * the connection failure hits the advance into chapter two, and the
     * position must stay at that advance point (finding 18). The dead URL
     * points at a CLOSED port - a real connection failure (a half-open socket
     * produces PARSING failures from the container sniffer, which is the
     * decoder/format class, not network).
     */
    @Test
    fun networkErrorPausesAndKeepsPosition() {
        MockWebServer().let { server ->
            server.start()
            val deadBase = server.url("/").toString()
            server.shutdown() // the port now refuses connections
            FakeHolder.bookRepository.detailsToReturn = BookDetails(
                book = Book(id = "playbook", source = BookSource.LIBRIVOX, title = "Playback Test", author = "Tester"),
                chapters = listOf(
                    Chapter("playbook-ch1", "playbook", BookSource.LIBRIVOX, 1, "Chapter One", "file://${audioDirFile("test-a.mp3")}", 3000),
                    Chapter("playbook-ch2", "playbook", BookSource.LIBRIVOX, 2, "Chapter Two", "${deadBase}b.mp3", 3000),
                    Chapter("playbook-ch3", "playbook", BookSource.LIBRIVOX, 3, "Chapter Three", "file://${audioDirFile("test-b.mp3")}", 3000),
                ),
            )
            FakeHolder.playbackErrorHolder.clear()
            try {
                startQueue()
                playFromTheStart()
                waitUntil(timeoutMs = 15_000) { controller.currentPosition >= 1000 }

                // The advance into the dead chapter fails at connection level.
                val error = awaitPublishedError()
                assertEquals(Kind.NETWORK, error.kind)
                assertTrue("network errors must stay retryable", error.canRetry)
                waitUntil { !controller.playWhenReady && !controller.isPlaying }
                assertEquals("no skipping on network errors", "playbook-ch2", onMain { controller.currentMediaItem?.mediaId })
                val position = onMain { controller.currentPosition }
                assertTrue(
                    "the position must not move past the failed advance: was $position",
                    position < 200L,
                )
            } finally {
                releaseController()
            }
        }
    }

    /**
     * F2.3 (D7): HTTP 403 re-resolves the details ONCE (fresh URLs) and
     * rebuilds the queue at the same index and position; the rebuild path
     * never calls restoreFromContinue again (the initial play-start restore
     * stays the only one).
     *
     * Determinism: the FIRST getBookDetails returns chapters whose URL is
     * permanently 403 (ExoPlayer's own loader retries cannot save it), and
     * every LATER call returns working file:// URLs - so a resumed playback
     * proves the rebuild fetched fresh details.
     */
    @Test
    fun http403ReResolvesAndResumesAtTheSamePoint() {
        MockWebServer().let { server ->
            server.start()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse().setResponseCode(403)
            }
            val base = server.url("/").toString()
            val bad = BookDetails(
                book = Book(id = "playbook", source = BookSource.LIBRIVOX, title = "Playback Test", author = "Tester"),
                chapters = listOf(
                    Chapter("playbook-ch1", "playbook", BookSource.LIBRIVOX, 1, "Chapter One", "${base}bad.mp3", 3000),
                    Chapter("playbook-ch2", "playbook", BookSource.LIBRIVOX, 2, "Chapter Two", "${base}bad.mp3", 3000),
                ),
            )
            val good = BookDetails(
                book = Book(id = "playbook", source = BookSource.LIBRIVOX, title = "Playback Test", author = "Tester"),
                chapters = listOf(
                    Chapter("playbook-ch1", "playbook", BookSource.LIBRIVOX, 1, "Chapter One", "file://${audioDirFile("test-a.mp3")}", 3000),
                    Chapter("playbook-ch2", "playbook", BookSource.LIBRIVOX, 2, "Chapter Two", "file://${audioDirFile("test-b.mp3")}", 3000),
                ),
            )
            val swap = SwapDetailsRepository(first = bad, rest = good)
            FakeHolder.bookRepository.detailsDelegate = swap
            FakeHolder.playbackErrorHolder.clear()
            try {
                startQueue(chapterId = "playbook-ch1", positionMs = 1000)
                // The first buffer attempts get the 403; the rebuild re-resolves
                // (fresh, working URLs) and playback resumes at 1000ms in the
                // SAME chapter.
                waitUntil(timeoutMs = 30_000) {
                    controller.currentMediaItem?.mediaId == "playbook-ch1" &&
                        controller.currentPosition >= 1000 &&
                        controller.isPlaying
                }
                // getBookDetails ran for the load AND the rebuild (fresh URLs).
                assertEquals(2, FakeHolder.bookRepository.detailsCalls.size)
                assertEquals(2, swap.calls.get())
                // The play-start restore fired exactly once; the rebuild did
                // not restore again.
                assertEquals(
                    1,
                    FakeHolder.playbackRepository.restoreCalls.count { it == "LIBRIVOX:playbook" },
                )
                assertEquals(
                    PlaybackSessionHolder.SessionBook("playbook", BookSource.LIBRIVOX),
                    sessionHolder.current.value,
                )
            } finally {
                FakeHolder.bookRepository.detailsDelegate = null
                releaseController()
                server.shutdown()
            }
        }
    }

    /**
     * F2.3: a book the listener REMOVED mid-play stays removed when its URL
     * goes stale (403) - the rebuild path neither restores the book nor
     * touches the session holder. The stale chapter responds 403 after a
     * delay, so the test can swap in working details while the error is in
     * flight (the re-resolve must produce fresh, working URLs).
     */
    @Test
    fun removedBookThatHits403StaysRemoved() {
        MockWebServer().let { server ->
            server.start()
            val audio = assetBytes("test-b.mp3")
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse()
                        .setResponseCode(403)
                        .setHeadersDelay(2, TimeUnit.SECONDS)
            }
            val base = server.url("/").toString()
            FakeHolder.bookRepository.detailsToReturn = BookDetails(
                book = Book(id = "playbook", source = BookSource.LIBRIVOX, title = "Playback Test", author = "Tester"),
                chapters = listOf(
                    Chapter("playbook-ch1", "playbook", BookSource.LIBRIVOX, 1, "Chapter One", "file://${audioDirFile("test-a.mp3")}", 3000),
                    Chapter("playbook-ch2", "playbook", BookSource.LIBRIVOX, 2, "Chapter Two", "${base}b.mp3", 3000),
                ),
            )
            val freshDetails = BookDetails(
                book = Book(id = "playbook", source = BookSource.LIBRIVOX, title = "Playback Test", author = "Tester"),
                chapters = listOf(
                    Chapter("playbook-ch1", "playbook", BookSource.LIBRIVOX, 1, "Chapter One", "file://${audioDirFile("test-a.mp3")}", 3000),
                    Chapter("playbook-ch2", "playbook", BookSource.LIBRIVOX, 2, "Chapter Two", "file://${audioDirFile("test-b.mp3")}", 3000),
                ),
            )
            FakeHolder.playbackErrorHolder.clear()
            val repo = FakeHolder.playbackRepository
            try {
                startQueue()
                playFromTheStart()

                // Remove the book WHILE it is playing (design 4.4 bullet 3).
                waitUntil(timeoutMs = 15_000) { repo.saveCalls.isNotEmpty() }
                runBlocking { repo.removeFromContinue("playbook", BookSource.LIBRIVOX) }
                val restoresAtRemoval = repo.restoreCalls.size

                // Auto-advance into the stale chapter; the 403 (delayed) then
                // drives the rebuild. Swap in the working details while the
                // delayed response is in flight. (waitUntil already evaluates
                // the condition on main; no inner onMain - it would deadlock.)
                waitUntil(timeoutMs = 25_000) {
                    controller.currentMediaItem?.mediaId == "playbook-ch2"
                }
                FakeHolder.bookRepository.detailsToReturn = freshDetails

                // The rebuild plays on with the fresh URLs.
                waitUntil(timeoutMs = 25_000) {
                    controller.isPlaying && controller.currentPosition > 0
                }
                assertTrue("the rebuild re-resolved the details", FakeHolder.bookRepository.detailsCalls.size >= 2)
                assertEquals(
                    "the rebuild must not restore a removed book",
                    restoresAtRemoval,
                    repo.restoreCalls.size,
                )
                // The removal mark survived every save since (the trash keeps
                // live progress; the session keeps playing the removed book).
                runBlocking {
                    val stored = repo.getPosition("playbook", BookSource.LIBRIVOX)
                    assertNotNull(stored)
                    assertNotNull("a rebuilt book must stay removed", stored!!.removedAt)
                }
            } finally {
                releaseController()
                server.shutdown()
            }
        }
    }

    /**
     * Re-check finding 1: a rebuild in flight must not override a newer user
     * request. Book A's first load 403s; the rebuild's re-fetch is GATED by
     * the test and IGNORES CANCELLATION (NonCancellable), so the
     * rebuildJob?.cancel() the new PLAY_BOOK fires cannot stop it - ONLY the
     * load-generation check can. The rebuild must not re-set A's queue: B
     * keeps playing and the session holder still names B.
     */
    @Test
    fun rebuildCannotOverrideANewUserRequest() {
        MockWebServer().let { server ->
            server.start()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse().setResponseCode(403)
            }
            val base = server.url("/").toString()
            val badA = BookDetails(
                book = Book(id = "rebuildA", source = BookSource.LIBRIVOX, title = "Book A", author = "Tester"),
                chapters = listOf(
                    Chapter("rebuildA-ch1", "rebuildA", BookSource.LIBRIVOX, 1, "A One", "${base}bad1.mp3", 3000),
                    Chapter("rebuildA-ch2", "rebuildA", BookSource.LIBRIVOX, 2, "A Two", "${base}bad2.mp3", 3000),
                ),
            )
            val goodA = BookDetails(
                book = Book(id = "rebuildA", source = BookSource.LIBRIVOX, title = "Book A", author = "Tester"),
                chapters = listOf(
                    Chapter("rebuildA-ch1", "rebuildA", BookSource.LIBRIVOX, 1, "A One", "file://${audioDirFile("test-a.mp3")}", 3000),
                    Chapter("rebuildA-ch2", "rebuildA", BookSource.LIBRIVOX, 2, "A Two", "file://${audioDirFile("test-b.mp3")}", 3000),
                ),
            )
            val goodB = BookDetails(
                book = Book(id = "userB", source = BookSource.LIBRIVOX, title = "Book B", author = "Tester"),
                chapters = listOf(
                    Chapter("userB-ch1", "userB", BookSource.LIBRIVOX, 1, "B One", "file://${audioDirFile("test-a.mp3")}", 3000),
                ),
            )
            val calls = java.util.concurrent.atomic.AtomicInteger(0)
            val gate = CountDownLatch(1)
            FakeHolder.bookRepository.detailsDelegate = object : ThrowingBookRepository() {
                override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails =
                    kotlinx.coroutines.withContext(
                        // NonCancellable on purpose (second re-check finding
                        // 4): the fetch IGNORES the rebuildJob cancellation
                        // that the new PLAY_BOOK fires, so ONLY the load
                        // generation check can prevent the override.
                        kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO,
                    ) {
                        when (bookId) {
                            "rebuildA" -> when (calls.incrementAndGet()) {
                                1 -> badA
                                else -> {
                                    // The rebuild's re-fetch parks here until
                                    // the user request has fully landed.
                                    gate.await(30, TimeUnit.SECONDS)
                                    goodA
                                }
                            }

                            "userB" -> goodB
                            else -> error("unexpected book $bookId")
                        }
                    }
            }
            FakeHolder.playbackErrorHolder.clear()
            try {
                startQueue(bookId = "rebuildA", firstChapterId = "rebuildA-ch1")
                // The 403 fires; the rebuild's fetch parks on the gate.
                waitUntil(timeoutMs = 20_000) { calls.get() >= 2 }

                // The user starts book B while the rebuild is in flight.
                // (waitUntil evaluates on main; no inner onMain - deadlock.)
                sendPlayBook(bookId = "userB", chapterId = "userB-ch1", positionMs = 0)
                waitUntil(timeoutMs = 20_000) {
                    controller.currentMediaItem?.mediaId == "userB-ch1" &&
                        controller.isPlaying &&
                        FakeHolder.playbackSessionHolder.current.value ==
                        PlaybackSessionHolder.SessionBook("userB", BookSource.LIBRIVOX)
                }

                // Release the (cancelled) rebuild: nothing may change.
                gate.countDown()
                Thread.sleep(1_500)
                assertEquals(
                    "the user's book must still be playing",
                    "userB-ch1",
                    onMain { controller.currentMediaItem?.mediaId },
                )
                assertEquals(
                    "the session holder must still name the user's book",
                    PlaybackSessionHolder.SessionBook("userB", BookSource.LIBRIVOX),
                    sessionHolder.current.value,
                )
                assertTrue(onMain { controller.isPlaying })
            } finally {
                FakeHolder.bookRepository.detailsDelegate = null
                releaseController()
                server.shutdown()
            }
        }
    }

    /**
     * Re-check finding 2 (gap 3b): a plain resume (NOT Retry) after a network
     * pause clears the published banner through the 5S RECOVERY GATE - not
     * through an AUTO transition. The resumed chapter is a 14-second WAV
     * (longer than RECOVERY_PROGRESS_MS = 10s), so when the banner clears the
     * player is STILL on chapter two: only the gate can have done it. The
     * dead port comes back to life (a second server on the SAME port) before
     * the plain play(), so the resumed chapter can actually play.
     */
    @Test
    fun plainPlayAfterANetworkPauseClearsTheBanner() {
        val server1 = MockWebServer()
        server1.start()
        val deadBase = server1.url("/").toString()
        val deadPort = server1.port
        server1.shutdown() // the port refuses connections for now

        val longCh2 = Chapter(
            "playbook-ch2", "playbook", BookSource.LIBRIVOX, 2, "Chapter Two",
            "${deadBase}b.mp3", 14_000,
        )
        FakeHolder.bookRepository.detailsToReturn = BookDetails(
            book = Book(id = "playbook", source = BookSource.LIBRIVOX, title = "Playback Test", author = "Tester"),
            chapters = listOf(
                Chapter("playbook-ch1", "playbook", BookSource.LIBRIVOX, 1, "Chapter One", "file://${audioDirFile("test-a.mp3")}", 3000),
                longCh2,
                Chapter("playbook-ch3", "playbook", BookSource.LIBRIVOX, 3, "Chapter Three", "file://${audioDirFile("test-b.mp3")}", 3000),
            ),
        )
        FakeHolder.playbackErrorHolder.clear()
        try {
            startQueue()
            playFromTheStart()
            waitUntil(timeoutMs = 15_000) { controller.currentPosition >= 1000 }

            // The advance into the dead chapter: NETWORK pause, banner up.
            awaitPublishedError()
            assertEquals(Kind.NETWORK, FakeHolder.playbackErrorHolder.error.value!!.kind)
            waitUntil { !controller.playWhenReady && !controller.isPlaying }
            assertEquals(
                "paused at the failed chapter",
                "playbook-ch2",
                onMain { controller.currentMediaItem?.mediaId },
            )

            // The network comes back (same port, serving a 14s WAV), then a
            // PLAIN play - not the Retry button: the queue and position are
            // untouched.
            val server2 = MockWebServer()
            server2.start(deadPort)
            server2.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    audioResponse(wavBytes(seconds = 14))
            }
            onMain {
                controller.prepare()
                controller.play()
            }

            // The 5s recovery gate must clear the banner while STILL playing
            // chapter two: with the 14s chapter, no AUTO transition can have
            // fired before currentPosition reaches the recovery point + 10s.
            waitUntil(timeoutMs = 25_000) {
                FakeHolder.playbackErrorHolder.error.value == null
            }
            assertEquals(
                "the gate (not an AUTO transition) must have cleared the banner",
                "playbook-ch2",
                onMain { controller.currentMediaItem?.mediaId },
            )
            assertTrue("playback must be running", onMain { controller.isPlaying })
            server2.shutdown()
        } finally {
            releaseController()
        }
    }

    /** A minimal mono 16-bit PCM WAV of [seconds] of silence (8 kHz). */
    private fun wavBytes(seconds: Int): ByteArray {
        val sampleRate = 8_000
        val samples = sampleRate * seconds
        val dataSize = samples * 2
        val out = java.io.ByteArrayOutputStream()
        fun le32(v: Int) {
            out.write(v and 0xff); out.write((v shr 8) and 0xff)
            out.write((v shr 16) and 0xff); out.write((v shr 24) and 0xff)
        }
        fun le16(v: Int) {
            out.write(v and 0xff); out.write((v shr 8) and 0xff)
        }
        out.write("RIFF".toByteArray()); le32(36 + dataSize); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le32(16); le16(1); le16(1)
        le32(sampleRate); le32(sampleRate * 2); le16(2); le16(16)
        out.write("data".toByteArray()); le32(dataSize)
        repeat(samples) { le16(0) }
        return out.toByteArray()
    }



    /**
     * Second re-check finding 2 (MAJOR): STOP during a rebuild fetch. The
     * gated re-fetch parks on the test's latch; STOP lands; the gate opens;
     * the rebuild must NOT resume, setMediaItems or force playWhenReady -
     * nothing plays, the holder stays clear and the service stays stopped
     * (both the rebuildJob cancellation and the generation bump guard this).
     */
    @Test
    fun stopDuringARebuildKeepsEverythingStopped() {
        MockWebServer().let { server ->
            server.start()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse().setResponseCode(403)
            }
            val base = server.url("/").toString()
            val bad = BookDetails(
                book = Book(id = "stopbook", source = BookSource.LIBRIVOX, title = "Stop Book", author = "Tester"),
                chapters = listOf(
                    Chapter("stopbook-ch1", "stopbook", BookSource.LIBRIVOX, 1, "One", "${base}bad.mp3", 3000),
                ),
            )
            val good = BookDetails(
                book = Book(id = "stopbook", source = BookSource.LIBRIVOX, title = "Stop Book", author = "Tester"),
                chapters = listOf(
                    Chapter("stopbook-ch1", "stopbook", BookSource.LIBRIVOX, 1, "One", "file://${audioDirFile("test-a.mp3")}", 3000),
                ),
            )
            val calls = java.util.concurrent.atomic.AtomicInteger(0)
            val gate = CountDownLatch(1)
            FakeHolder.bookRepository.detailsDelegate = object : ThrowingBookRepository() {
                override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails =
                    kotlinx.coroutines.withContext(
                        // NonCancellable: only the generation bump can stop
                        // this fetch after STOP (cancellation is not enough).
                        kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO,
                    ) {
                        when (calls.incrementAndGet()) {
                            1 -> bad
                            else -> {
                                gate.await(30, TimeUnit.SECONDS)
                                good
                            }
                        }
                    }
            }
            FakeHolder.playbackErrorHolder.clear()
            try {
                startQueue(bookId = "stopbook", firstChapterId = "stopbook-ch1")
                waitUntil(timeoutMs = 20_000) { calls.get() >= 2 }

                // STOP while the rebuild's fetch parks on the gate. STOP
                // releases the SESSION (the test controller disconnects -
                // nothing can play), clears the holder and stops the service.
                sendStop()
                waitUntil(timeoutMs = 15_000) {
                    FakeHolder.playbackSessionHolder.current.value == null
                }

                // NOW the gate opens: the NonCancellable fetch returns to a
                // CANCELLED rebuild - and the generation check drops it.
                gate.countDown()
                Thread.sleep(1_500)

                assertTrue(
                    "the holder must stay cleared",
                    FakeHolder.playbackSessionHolder.current.value == null,
                )
                assertEquals(
                    "no third getBookDetails may run for the dropped rebuild",
                    2,
                    FakeHolder.bookRepository.detailsCalls.size,
                )
            } finally {
                FakeHolder.bookRepository.detailsDelegate = null
                releaseController()
                server.shutdown()
            }
        }
    }

    /**
     * F2.3 (D7): decoder/format errors skip the broken chapter, capped at
     * MAX_CONSECUTIVE_ERRORS - the cap stops playback instead of advancing
     * into the (good) remainder, and a CONTENT error is published.
     */
    @Test
    fun decoderErrorsSkipAndTheCapStops() {
        MockWebServer().let { server ->
            server.start()
            val garbage = "definitely not an audio container".toByteArray()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "audio/mpeg")
                        .setBody(garbage.toString(Charsets.ISO_8859_1))
            }
            val base = server.url("/").toString()
            FakeHolder.bookRepository.detailsToReturn = BookDetails(
                book = Book(id = "playbook", source = BookSource.LIBRIVOX, title = "Playback Test", author = "Tester"),
                chapters = listOf(
                    Chapter("playbook-ch1", "playbook", BookSource.LIBRIVOX, 1, "Chapter One", "${base}bad1.mp3", 3000),
                    Chapter("playbook-ch2", "playbook", BookSource.LIBRIVOX, 2, "Chapter Two", "${base}bad2.mp3", 3000),
                    Chapter("playbook-ch3", "playbook", BookSource.LIBRIVOX, 3, "Chapter Three", "${base}bad3.mp3", 3000),
                    Chapter("playbook-ch4", "playbook", BookSource.LIBRIVOX, 4, "Chapter Four", "file://${audioDirFile("test-a.mp3")}", 3000),
                ),
            )
            FakeHolder.playbackErrorHolder.clear()
            try {
                startQueue(firstChapterId = "playbook-ch1")
                // The load sets playWhenReady = true: the parse errors start
                // immediately, so waiting for isPlaying would race the skips.
                // bad1 -> skip -> bad2 -> skip -> bad3 -> cap: pause and publish.
                awaitPublishedError()
                assertEquals(Kind.CONTENT, FakeHolder.playbackErrorHolder.error.value!!.kind)
                waitUntil { !controller.playWhenReady && !controller.isPlaying }
                assertEquals(
                    "the cap must stop before the good chapter",
                    "playbook-ch3",
                    onMain { controller.currentMediaItem?.mediaId },
                )
            } finally {
                releaseController()
                server.shutdown()
            }
        }
    }

    /**
     * F2.5 (H3): a book switch saves the OUTGOING book's position (the
     * pre-switch force save) and never writes 0:00 for the incoming book -
     * the queue is set with items+index+position in ONE call, and a
     * playlist-changed transition saves nothing.
     */
    @Test
    fun bookSwitchSavesOutgoingPositionAndNeverZeroForIncoming() {
        val repo = FakeHolder.playbackRepository
        startQueue()
        try {
            playFromTheStart()
            pauseAndConfirmOnTheSession()
            val pausedAt = onMain { controller.currentPosition }
            // The pause itself saved (onIsPlayingChanged(false)); from here the
            // player is paused, so only the switch's outgoing save can follow.
            waitUntil(timeoutMs = 15_000) { hasSaveFor("playbook") }
            val playbookSavesBeforeSwitch = repo.saveCalls.size

            FakeHolder.bookRepository.detailsToReturn = BookDetails(
                book = Book(id = "bookB", source = BookSource.LIBRIVOX, title = "Book B", author = "Tester"),
                chapters = listOf(
                    Chapter("bookB-ch1", "bookB", BookSource.LIBRIVOX, 1, "B One", "file://${audioDirFile("test-b.mp3")}", 3000),
                    Chapter("bookB-ch2", "bookB", BookSource.LIBRIVOX, 2, "B Two", "file://${audioDirFile("test-a.mp3")}", 3000),
                ),
            )
            sendPlayBook(bookId = "bookB", chapterId = "bookB-ch1", positionMs = 1000)
            waitUntil { hasSaveFor("bookB") }

            // Exactly ONE playbook save followed the switch: the outgoing one.
            val playbookSaves = repo.saveCalls.filter { it.bookId == "playbook" }
            assertEquals(
                "the switch must save the outgoing book exactly once",
                playbookSavesBeforeSwitch + 1,
                playbookSaves.size,
            )
            assertTrue(
                "the outgoing save must carry the paused position ($pausedAt), was ${playbookSaves.last().positionMs}",
                playbookSaves.last().positionMs >= pausedAt - 200,
            )
            // The incoming book never gets a 0:00 save on the resumed chapter
            // (auto-advance into bookB-ch2 legitimately saves a chapter start).
            assertTrue(
                repo.saveCalls
                    .filter { it.bookId == "bookB" && it.chapterId == "bookB-ch1" }
                    .all { it.positionMs > 0 },
            )
        } finally {
            releaseController()
        }
    }

    private fun hasSaveFor(bookId: String): Boolean {
        val saves = FakeHolder.playbackRepository.saveCalls
        return (0 until saves.size).any { i -> saves[i].bookId == bookId }
    }

    /**
     * F2.5: the exit path saves FIRST and clears the holder AFTER, in one
     * NonCancellable job - while paused, no periodic save can fake the exit
     * save, so a new save after STOP is the teardown's.
     */
    @Test
    fun exitSaveLandsBeforeTheHolderClears() {
        val repo = FakeHolder.playbackRepository
        startQueue()
        try {
            playFromTheStart()
            // Let playback actually advance, so the paused position is > 0:00
            // (a pause at 0:00 could not tell a real exit save from a zeroed
            // one).
            waitUntil(timeoutMs = 15_000) { controller.currentPosition >= 500 }
            pauseAndConfirmOnTheSession()
            // The pause itself saved (onIsPlayingChanged(false)); from here the
            // player is paused, so only the exit save can follow. The holder
            // was set by the load and must STILL be set when STOP arrives.
            waitUntil(timeoutMs = 15_000) { repo.saveCalls.isNotEmpty() }
            assertEquals(
                PlaybackSessionHolder.SessionBook("playbook", BookSource.LIBRIVOX),
                FakeHolder.playbackSessionHolder.current.value,
            )
            val savesBeforeStop = repo.saveCalls.size
            val pausedPosition = onMain { controller.currentPosition }

            sendStop()
            waitUntil(timeoutMs = 15_000) { FakeHolder.playbackSessionHolder.current.value == null }
            assertEquals(
                "exactly the exit save follows the STOP (paused: no periodic saves)",
                savesBeforeStop + 1,
                repo.saveCalls.size,
            )
            val exitSave = repo.saveCalls.last()
            assertEquals("playbook", exitSave.bookId)
            assertTrue(
                "the exit save must carry the paused position ($pausedPosition), was ${exitSave.positionMs}",
                exitSave.positionMs >= pausedPosition - 200,
            )
            // Observed AT save time (finding 17): the holder was still set
            // when the exit save ran, and only cleared afterwards.
            assertTrue(
                "the exit save must land while the holder is still set",
                repo.holderSetAtSave.last(),
            )
        } finally {
            releaseController()
        }
    }

    /**
     * F2.4 (S4/A4): PLAY_BOOK is granted only to THIS app's own controllers.
     * The grant decision itself is tested with Media3's test-only
     * ControllerInfo (F2 review finding 15): a foreign package gets the
     * DEFAULT session commands (no PLAY_BOOK/STOP) and the default transport
     * player commands (play/pause/seek stay usable for system UI and
     * Bluetooth); the app's own package gets the custom commands. The
     * own-package wire case is additionally proven by every other test here.
     */
    @Test
    fun foreignPackageControllerCannotSendPlayBook() {
        startQueue()
        try {
            val service = PlaybackService.latestInstance
            assertNotNull("a service instance must be running", service)

            val foreign = testControllerInfo("com.example.foreign")
            val foreignResult = onMain { service!!.connectionResultFor(foreign) }
            assertFalse(
                "a foreign controller must NOT hold PLAY_BOOK",
                foreignResult.availableSessionCommands.contains(
                    SessionCommand(PlaybackCommands.COMMAND_PLAY_BOOK, Bundle.EMPTY),
                ),
            )
            assertFalse(
                "a foreign controller must NOT hold STOP",
                foreignResult.availableSessionCommands.contains(
                    SessionCommand(PlaybackCommands.COMMAND_STOP, Bundle.EMPTY),
                ),
            )
            assertTrue(
                "system UI transport must keep play/pause",
                foreignResult.availablePlayerCommands.contains(androidx.media3.common.Player.COMMAND_PLAY_PAUSE),
            )
            assertTrue(
                "system UI transport must keep seeking",
                foreignResult.availablePlayerCommands.contains(androidx.media3.common.Player.COMMAND_SEEK_TO_MEDIA_ITEM),
            )

            val own = testControllerInfo(context.packageName)
            val ownResult = onMain { service!!.connectionResultFor(own) }
            assertTrue(
                "the app's own controller holds PLAY_BOOK",
                ownResult.availableSessionCommands.contains(
                    SessionCommand(PlaybackCommands.COMMAND_PLAY_BOOK, Bundle.EMPTY),
                ),
            )
            assertTrue(
                "the app's own controller holds STOP",
                ownResult.availableSessionCommands.contains(
                    SessionCommand(PlaybackCommands.COMMAND_STOP, Bundle.EMPTY),
                ),
            )

            // The own-package controller really holds the custom commands.
            val commands = onMain { controller.availableSessionCommands }
            assertTrue(
                commands.contains(
                    SessionCommand(PlaybackCommands.COMMAND_PLAY_BOOK, Bundle.EMPTY),
                ),
            )
        } finally {
            releaseController()
        }
    }

    /**
     * F2.1/F2.9 (A3): a DOWNLOADED book plays from file:// while the server
     * is offline. The details run through the REAL repository chain (router +
     * LibriVox over MockWebServer + the real BookCache over the pinned test
     * database), so the local path must survive getBookDetails' read-back.
     */
    @Test
    fun downloadedBookPlaysFromFileWithServerOffline() {
        MockWebServer().let { server ->
            server.start()
            val feed = feedJson(server, bookId = "1111")
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    when {
                        request.path!!.startsWith("/audiobooks") ->
                            MockResponse().setResponseCode(200)
                                .setHeader("Content-Type", "application/json").setBody(feed)
                        else -> audioResponse(assetBytes("test-a.mp3"))
                    }
            }
            val monitor = ControllableNetworkMonitor(online = true)
            val database = FakeHolder.database
            val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }
            val api = Retrofit.Builder()
                .baseUrl(server.url("/"))
                .client(OkHttpClient())
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(LibriVoxApi::class.java)
            val realLibrivox = LibriVoxBookRepository(
                api = api,
                bookDao = database.bookDao(),
                chapterDao = database.chapterDao(),
                bookCache = RoomBookCache(database, database.bookDao(), database.chapterDao()),
                searchCacheDao = database.searchCacheDao(),
                networkMonitor = monitor,
                json = json,
                settingsRepository = FakeHolder.settingsRepository,
            )
            val router = BookRepositoryRouter(
                realLibrivox,
                ThrowingBookRepository(),
                ThrowingBookRepository(),
                ThrowingBookRepository(),
                ThrowingBookRepository(),
                monitor,
            )
            FakeHolder.bookRepository.detailsDelegate = router
            FakeHolder.playbackErrorHolder.clear()
            try {
                // ONLINE: the real chain fetches, caches, and plays.
                startQueue(bookId = "1111", firstChapterId = "1111-s1")
                playFromTheStart()
                waitUntil { !controller.isPlaying } // 3-second track plays out

                // "Download": the worker's write path, on the same row.
                runBlocking {
                    database.chapterDao().updateDownloadStatus(
                        "1111-s1", true, audioDirFile("test-a.mp3"), System.currentTimeMillis(),
                    )
                }

                // OFFLINE: the server dies, the monitor says offline.
                monitor.online = false
                server.shutdown()
                val requestsBefore = -1 // the server cannot answer anymore
                FakeHolder.playbackErrorHolder.clear()

                sendPlayBook(bookId = "1111", chapterId = "1111-s1", positionMs = 0)
                waitUntil(timeoutMs = 20_000) {
                    controller.currentMediaItem?.mediaId == "1111-s1" &&
                        controller.isPlaying
                }
                assertTrue(
                    "offline playback must publish no error",
                    FakeHolder.playbackErrorHolder.error.value == null,
                )
            } finally {
                FakeHolder.bookRepository.detailsDelegate = null
                releaseController()
                runCatching { server.shutdown() }
            }
        }
    }

    // --- Helpers ---

    private fun assetBytes(name: String): ByteArray {
        val instrumentationContext =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context
        return instrumentationContext.assets.open(name).use { it.readBytes() }
    }

    private fun audioResponse(bytes: ByteArray): MockResponse =
        MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", "audio/mpeg")
            .setBody(okio.Buffer().write(bytes))

    /** Minimal LibriVox feed for the offline-download test; ids match the test's assertions. */
    private fun feedJson(server: MockWebServer, bookId: String): String {
        val base = server.url("/").toString()
        return """
            {"books":[{
                "id":"$bookId","title":"Offline Test","language":"English",
                "totaltimesecs":6,
                "authors":[{"first_name":"Test","last_name":"Author"}],
                "genres":[],
                "sections":[
                    {"id":"$bookId-s1","section_number":"1","title":"Chapter One",
                     "listen_url":"${base}a.mp3","playtime":"3","readers":[]},
                    {"id":"$bookId-s2","section_number":"2","title":"Chapter Two",
                     "listen_url":"${base}b.mp3","playtime":"3","readers":[]}
                ]
            }]}
        """.trimIndent()
    }

    /** NetworkMonitor with a mutable online flag (offline-phase tests). */
    private class ControllableNetworkMonitor(var online: Boolean) : NetworkMonitor {
        override val isOnline = kotlinx.coroutines.flow.flowOf(true)
        override fun isCurrentlyOnline(): Boolean = online
        override fun isOnWifi(): Boolean = true
    }

    /**
     * Returns [first] on the first getBookDetails call and [rest] afterwards:
     * the 403-rebuild test's bad-then-fresh details (the rebuild must observe
     * fresh URLs; ExoPlayer's own loader retries must not save the load).
     */
    private class SwapDetailsRepository(
        private val first: BookDetails,
        private val rest: BookDetails,
    ) : ThrowingBookRepository() {
        val calls = java.util.concurrent.atomic.AtomicInteger(0)

        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails =
            if (calls.incrementAndGet() == 1) first else rest
    }

    /** A delegate that always fails: the router's non-LibriVox branches in the offline test. */
    private open class ThrowingBookRepository : org.readaloud.app.domain.repository.BookRepository {
        override suspend fun search(query: org.readaloud.app.domain.model.SearchQuery): List<Book> =
            throw java.io.IOException("unused in this test")

        override suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails =
            throw java.io.IOException("unused in this test")

        override suspend fun getNewReleases(source: BookSource, page: Int): List<Book> =
            throw java.io.IOException("unused in this test")

        override fun getBookmarks(): kotlinx.coroutines.flow.Flow<List<Book>> =
            kotlinx.coroutines.flow.flowOf(emptyList())

        override suspend fun setBookmarked(book: Book, bookmarked: Boolean) = Unit

        override suspend fun getCachedBook(bookId: String, source: BookSource): Book? = null

        override suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails? = null
    }

    /** Runs the send on main; failures are swallowed (a dying session is a legal loser). */
    private suspend fun catchingSend(block: suspend () -> Unit) {
        org.readaloud.app.util.catching { block() }
    }

    /**
     * Releases only the controller. The service is deliberately left running
     * between tests: stopping it per-test races with the next test's PLAY_BOOK
     * (stopSelf is async - a request arriving between stopSelf and onDestroy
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
        private var lastController: MediaController? = null

        /**
         * A test-only ControllerInfo (media3 1.11's 8-arg factory, with the
         * trusted flag set - a real controller of a signed app IS trusted).
         */
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        private fun testControllerInfo(packageName: String): androidx.media3.session.MediaSession.ControllerInfo =
            androidx.media3.session.MediaSession.ControllerInfo.createTestOnlyControllerInfo(
                packageName,
                android.os.Process.myUid(),
                3,
                3,
                1,
                true,
                Bundle.EMPTY,
                false,
            )

        /** Non-blocking send scope: launches on main, never parks the looper. */
        private val sendScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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
            return holder[0]?.also { lastController = it }
                ?: throw IllegalStateException("controller is null")
        }

        private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (onMain(condition)) return
                Thread.sleep(100)
            }
            val dump = lastController?.let { c ->
                runCatching {
                    "controllerConnected=${c.isConnected} items=${c.mediaItemCount}" +
                        " cur=${c.currentMediaItem?.mediaId} state=${c.playbackState}" +
                        " playing=${c.isPlaying}"
                }.getOrDefault("controller gone")
            } ?: "no controller"
            assertTrue("condition not met within ${timeoutMs}ms | $dump", onMain(condition))
        }

        /**
         * Stops the service once the whole class is done. This runs outside every
         * test, so nothing here may create the service: with no test running there
         * is no Hilt component, and a service created now fails its injection,
         * which kills the process.
         *
         * The stop has to be timed against Media3: the player is first left
         * paused and Media3's update for that pause is awaited
         * ([pauseAndLetMedia3Settle]); the STOP command (F2.4) then withdraws
         * the grace period, so nothing re-asserts the service after it.
         */
        @JvmStatic
        @org.junit.AfterClass
        fun tearDownClass() {
            val context = appContextForTearDown ?: return
            appContextForTearDown = null
            if (!serviceIsRunning(context)) return
            // Best effort: the exit test may have STOPped the service already;
            // a re-bind here would spawn a service with no Hilt component that
            // can never play. Whatever fails below, do not fail the class.
            runCatching {
                val controller = connectController(context)
                try {
                    if (onMain { controller.mediaItemCount == 0 }) return
                    pauseAndLetMedia3Settle(context, controller)
                    sendScope.launch { org.readaloud.app.util.catching { controller.sendStop() } }
                    val deadline = System.currentTimeMillis() + 10_000
                    while (System.currentTimeMillis() < deadline && serviceIsRunning(context)) {
                        Thread.sleep(100)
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
                .any { it.service.className == PlaybackService::class.java.name }
    }
}
