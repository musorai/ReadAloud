// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import org.readaloud.app.testing.scrollToHomeShelf
import androidx.compose.ui.test.hasText
import android.content.Context
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import javax.inject.Inject
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookDetails
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Chapter
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.service.PlaybackSessionHolder
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.player.PlayerTags

/**
 * E2E: the Home shelf register rows (docs/e2e-testing.md Phase 11, control
 * matrix) named in REVIEW_REMEDIATION_PLAN task F10.1: sharedCardAcrossLanes,
 * laneErrorIsolation and resumeFromCard. The class's OTHER register rows
 * (coldStart, offlineUsable, completionUpdatesShelf, lastPlayedOrder,
 * filterDoesNotHideHistory, sourceSwitchReloadsLanes, unicodeRtlLongTitle,
 * accessibleLabels) are written nowhere - the cold-start intent is partially
 * covered by HomeE2ETest (under different method names); the rest are
 * uncovered and stay listed for the end-of-program register pass.
 *
 * Playback is started the way the app really does it from a Home card: the
 * resume action fires [org.readaloud.app.service.PlaybackService.startPlayback]
 * (the startForegroundService intent carrying book/chapter/position) and the
 * REAL service builds the queue. What the test asserts comes from the pinned
 * fakes: the restore call, the session holder, and the first position save -
 * which is only observable with genuinely playable audio, so the queue is
 * seeded over the bundled test MP3s (the same files the service integration
 * test plays).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class HomeShelvesE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // F8.5 review round: the reset runs BEFORE the activity launches (order
    // 1 vs 2), so the fresh HomeViewModel fetches THIS test's state instead
    // of the previous test's (a same-identity seed would otherwise be
    // deduped by the follows StateFlow and planned from a stale cache).
    @get:Rule(order = 1)
    val reset = org.readaloud.app.testing.FakeHolderResetRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Inject
    @dagger.hilt.android.qualifiers.ApplicationContext
    lateinit var injectedContext: Context

    private val book1: Book = org.readaloud.app.testing.fakeBooks[0]

    @Before
    fun setup() {
        hiltRule.inject()
    }

    companion object {
        /**
         * The resume test leaves the REAL service with a loaded queue. Stop it
         * here, with the Media3 settle dance, so its final position save and
         * notification re-assert land inside THIS class instead of a later
         * class's fakes - and drop the audio the test copied into app storage.
         */
        @JvmStatic
        @org.junit.AfterClass
        fun stopPlaybackServiceAndCleanUp() {
            org.readaloud.app.testing.PlaybackServiceTearDown.stopAndSettle(
                androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            )
            java.io.File(
                androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>().filesDir,
                "test-audio",
            ).deleteRecursively()
        }
    }

    /** The personal-lane item for book1, saved at chapter 2. */
    private fun continueItem(positionMs: Long = 45_000L) = ContinueItem(
        book = book1,
        position = PlaybackPosition(
            bookId = book1.id,
            bookSource = book1.source,
            chapterId = "${book1.id}-ch2",
            positionMs = positionMs,
            updatedAt = System.currentTimeMillis(),
        ),
        chapterIndex = 1,
        chapterCount = 3,
        progressFraction = 0.5f,
        isFinished = false,
    )

    @Test
    fun preferenceActionsChangeIndependentlyAndUndoRestoresBoth() {
        val feedback = "feedback.rec:LIBRIVOX:book1"
        val undo = composeRule.activity.getString(org.readaloud.app.R.string.home_skip_undo)
        composeRule.waitUntil(5000) {
            composeRule.onAllNodesWithTag(feedback).fetchSemanticsNodes().isNotEmpty()
        }
        fun pick(action: String, expected: Int) {
            composeRule.onNode(hasTestTag(feedback) and hasAnyAncestor(
                hasTestTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
            )).performScrollTo().performClick()
            composeRule.onNodeWithText(composeRule.activity.getString(expected)).assertExists()
            composeRule.onNodeWithTag("feedback.$action").performClick()
            composeRule.waitUntil(5000) { composeRule.onAllNodesWithText(undo).fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithText(undo).performClick()
            composeRule.waitUntil(5000) { composeRule.onAllNodesWithText(undo).fetchSemanticsNodes().isEmpty() }
        }
        pick("MORE", org.readaloud.app.R.string.feedback_more)
        pick("LESS", org.readaloud.app.R.string.feedback_less)
        composeRule.onNode(hasTestTag(feedback) and hasAnyAncestor(
                hasTestTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
            )).performScrollTo().performClick()
        composeRule.onNodeWithText(composeRule.activity.getString(org.readaloud.app.R.string.feedback_more)).assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(org.readaloud.app.R.string.feedback_less)).assertExists()
    }

    @Test
    fun finishedFeedbackAddsARecordingToListenAgainAndReverses() {
        val feedback = "feedback.rec:LIBRIVOX:book1"
        composeRule.waitUntil(5000) {
            composeRule.onAllNodesWithTag(feedback).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasTestTag(feedback) and hasAnyAncestor(
                hasTestTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1")
            )).performScrollTo().performClick()
        composeRule.onNodeWithTag("feedback.FINISHED").performClick()
        composeRule.awaitTag(HomeTags.SNACKBAR)
        composeRule.onNodeWithTag("home.shelves").performScrollToNode(hasTestTag("home.listenAgain"))
        composeRule.onNodeWithTag("home.listenAgain").performClick()
        val row = "listenAgain.LIBRIVOX.book1"
        composeRule.awaitTag(row)
        composeRule.onNodeWithText(composeRule.activity.getString(org.readaloud.app.R.string.listen_again_unmark)).performClick()
        composeRule.waitUntil(5000) { composeRule.onAllNodesWithTag(row).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun listenAgainGroupsOnlyVerifiedAlternativesAndKeepsNarratorsDistinct() {
        val recorded = continueItem().copy(isFinished = true,
            book = book1.copy(workKey = "work-verified", narrator = "First"))
        FakeHolder.playbackRepository.continueItems.value =
            listOf(recorded, recorded.copy(book = recorded.book.copy(id = "other", narrator = "Second")))
        composeRule.scrollToHomeShelf("manage_profiles")
        composeRule.onNodeWithTag("home.listenAgain").performClick()
        composeRule.awaitTag("listenAgain.LIBRIVOX.book1")
        composeRule.onNodeWithTag("listenAgain.LIBRIVOX.other").assertExists()
        composeRule.onNodeWithText(composeRule.activity.getString(org.readaloud.app.R.string.listen_again_variants)).assertExists()
    }

    /**
     * Register row: "Lanes render with one shared BookCard; consistent across
     * personal/public". The same book appears in the personal lane (Continue
     * Listening) and the public lane (Balanced); both render the
     * shared card - same tag scheme, same title - and both open the SAME
     * book detail on tap.
     */
    @Test
    fun sharedCardAcrossLanes() {
        FakeHolder.playbackRepository.continueItems.value = listOf(continueItem())
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")

        // The personal lane's card and the public lane's card carry the same
        // shared-card tag scheme: CARD.<lane>.<source>.<id>.
        val personalTag = "${HomeTags.CARD}.CONTINUE_LISTENING.LIBRIVOX.book1"
        val publicTag = "${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1"
        // The Balanced shelf may separate the two cards by more than one screen.
        fun showCard(tag: String) {
            composeRule.onNodeWithTag("home.shelves").performScrollToNode(hasTestTag(tag))
            composeRule.onNode(hasTestTag(tag) and androidx.compose.ui.test.hasText("Test Book One")).assertExists()
        }
        showCard(personalTag)
        showCard(publicTag)

        // Consistent behaviour: the public lane's card opens the shared detail.
        composeRule.onNodeWithTag(publicTag).performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        composeRule.onNodeWithText("Test Book One").assertExists()
        composeRule.onNodeWithTag("nav.back").performClick()

        // ... and the personal lane's card opens the same detail.
        showCard(personalTag)
        composeRule.onNodeWithTag(personalTag).performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        composeRule.onNodeWithText("Test Book One").assertExists()
    }

    /**
     * Register row: "Per-lane error isolation (a failed remote lane keeps
     * personal lanes)". The remote Continue Your Series lane fails its
     * provider fetch and shows its own retry affordance; the personal
     * Continue Listening lane and the public discovery lane keep rendering.
     */
    @Test
    fun laneErrorIsolation() {
        // The personal lane has content.
        FakeHolder.playbackRepository.continueItems.value = listOf(continueItem())
        // The remote series lane's provider fetch fails: a SERIES follow on a
        // source whose listing lookup throws. (ABS_SERVER is entity-supported
        // in the test graph and never probed for a cross-provider partner, so
        // the failure is the lane's only network-shaped work.)
        FakeHolder.entitySearchRepository.seriesBooks = { _ ->
            throw java.io.IOException("provider listing failed")
        }
        FakeHolder.followRepository.follows.value = listOf(
            Follow(
                id = "SERIES:ABS_SERVER:ser1",
                type = FollowEntityType.SERIES,
                source = BookSource.ABS_SERVER,
                externalId = "ser1",
                displayName = "Failing Series",
                followedAt = System.currentTimeMillis(),
            ),
        )

        // The failed remote lane carries its own retry affordance. The
        // interests invitation (discovery design 1) sits above the lanes, so
        // the CONTINUE_SERIES section may sit below the fold: scroll it into
        // view, then await its retry affordance.
        composeRule.waitUntil(timeoutMillis = 5000) {
            runCatching {
                composeRule.onNodeWithTag("home.shelves").performScrollToNode(hasTestTag("${HomeTags.SHELF_RETRY}.CONTINUE_SERIES"))
            }.isSuccess
        }
        composeRule.awaitTag("${HomeTags.SHELF_RETRY}.CONTINUE_SERIES")
        // ... while the personal lane keeps its card ...
        composeRule.onNodeWithTag("home.shelves").performScrollToNode(
            hasTestTag("${HomeTags.CARD}.CONTINUE_LISTENING.LIBRIVOX.book1")
        )
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_LISTENING.LIBRIVOX.book1")
            .assertExists()
        // Scroll the public lane into the smaller viewport before asserting its card.
        val publicCard = "${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.LIBRIVOX.book1"
        composeRule.waitUntil(timeoutMillis = 8000) {
            runCatching {
                composeRule.onNodeWithTag("home.shelves").performScrollToNode(hasTestTag(publicCard))
            }.isSuccess
        }
        composeRule.onNodeWithTag(publicCard).assertExists()
    }

    /**
     * Register row: "Resume from card starts at saved position". The card's
     * resume action starts playback at the SAVED chapter and position (not
     * from the beginning): the service restores the book at the play-start
     * choke point, holds the session, and the queue's first position save
     * names the SAVED chapter with a position past its start - a from-scratch
     * start would first save the resumed chapter at ~0 after playing the
     * earlier chapter.
     */
    @Test
    fun resumeFromCard() {
        // Stop the stale service from any previous class's playback: its
        // idle queue (book1, ended at chapter 2) would otherwise produce an
        // OUTGOING position save (loadAndPlay's first statement) inside this
        // test's save window, failing the resume assertion. In a fresh
        // process there is no service and this is a no-op.
        org.readaloud.app.testing.PlaybackServiceTearDown.stopAndSettle(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
        )
        // The queue book1 resumes into: two REAL chapters over the bundled
        // 3-second test MP3s. The saved position (45s) sits past chapter 2's
        // file end, so a correct resume clamps straight to chapter 2's end.
        val instrumentationContext =
            InstrumentationRegistry.getInstrumentation().context
        val appContext: Context = injectedContext
        val audioDir = File(appContext.filesDir, "test-audio").apply { mkdirs() }
        listOf("test-a.mp3", "test-b.mp3").forEach { name ->
            instrumentationContext.assets.open(name).use { input ->
                File(audioDir, name).outputStream().use { output -> input.copyTo(output) }
            }
        }
        val fileA = File(audioDir, "test-a.mp3").absolutePath
        val fileB = File(audioDir, "test-b.mp3").absolutePath
        FakeHolder.bookRepository.detailsToReturn = BookDetails(
            book = book1,
            chapters = listOf(
                Chapter("${book1.id}-ch1", book1.id, book1.source, 1, "Chapter 1", "file://$fileA", 3000),
                Chapter("${book1.id}-ch2", book1.id, book1.source, 2, "Chapter 2", "file://$fileB", 3000),
            ),
        )
        FakeHolder.playbackRepository.continueItems.value = listOf(continueItem())
        // The resume position IS the persisted position in the real store
        // (the service's restore reads it back): seed it too, so the service
        // clamps to the saved chapter/position regardless of which channel
        // it reads.
        kotlinx.coroutines.runBlocking {
            FakeHolder.playbackRepository.savePosition(continueItem().position)
        }

        // The save window opens just before the tap and after the seed save
        // above: the stale service was stopped at the start of the test, so
        // no OUTGOING save can land in it, and the resume's own seek save
        // (which a fast device makes while the load is still settling) is
        // inside it.
        val savesBeforeResume = FakeHolder.playbackRepository.saveCalls.size

        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")
        composeRule.onNodeWithTag("${HomeTags.CARD}.CONTINUE_LISTENING.LIBRIVOX.book1.resume")
            .performClick()

        // The player opened on top of the resume.
        composeRule.awaitTag(PlayerTags.PLAY_PAUSE, timeoutMs = 15_000)

        val repo = FakeHolder.playbackRepository
        // The service set the queue up (restore is loadAndPlay's LAST
        // statement), so everything after this point belongs to THIS resume.
        composeRule.waitUntil(timeoutMillis = 15_000) {
            repo.restoreCalls.contains("LIBRIVOX:book1")
        }

        // The session is held for the resumed book...
        val holder = FakeHolder.playbackSessionHolder
        composeRule.waitUntil(timeoutMillis = 5000) {
            holder.current.value == PlaybackSessionHolder.SessionBook(book1.id, book1.source)
        }

        // ... and the queue's position saves prove the resume went to the
        // SAVED chapter past its start: the resume seek (45s, past both
        // chapters' files) clamps to chapter 2's end and saves there. A
        // from-scratch start would only ever save chapter 2 at ~0 right
        // after playing chapter 1 through. (The ~0 save for chapter 1 is
        // loadAndPlay's setMediaItems playlist-change artifact.) Read by
        // index: the service appends from the main thread while this runs
        // on the instrumentation thread.
        composeRule.waitUntil(timeoutMillis = 15_000) {
            (savesBeforeResume until repo.saveCalls.size)
                .any { repo.saveCalls[it].chapterId == "${book1.id}-ch2" &&
                    repo.saveCalls[it].positionMs > 500 }
        }
        val chapter2Saves = (savesBeforeResume until repo.saveCalls.size)
            .map { repo.saveCalls[it] }
            .filter { it.chapterId == "${book1.id}-ch2" }
        assertTrue("no position saved for the resumed chapter", chapter2Saves.isNotEmpty())
        assertTrue(
            "resume started from the beginning (chapter-2 saves at " +
                chapter2Saves.joinToString { "${it.positionMs}ms" } +
                "; all saves: " + FakeHolder.playbackRepository.saveCalls
                    .joinToString { it.chapterId + "@" + it.positionMs } + ")",
            chapter2Saves.any { it.positionMs > 500 },
        )
    }
}
