// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.EnrichmentConfidence
import org.readaloud.app.domain.model.EnrichmentRecord
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.player.PlayerTags
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * E2E: the enrichment register row (docs/e2e-testing.md Phase 15): the opt-in
 * detail enrichment renders with its provenance (the linked work and the
 * provider it came from), and a MISSING enrichment record never blocks
 * playback - the detail still opens and Play still reaches the player.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class EnrichmentE2ETest {
    companion object {
        /**
         * Tests in this class start the real PlaybackService; stop it after
         * the class so its queue cannot keep playing into the next class and
         * save positions into the shared fakes (a full-suite run saw a later
         * class's recommendation lane suppress a book this queue was still
         * playing).
         */
        @org.junit.AfterClass
        @JvmStatic
        fun stopPlaybackService() {
            org.readaloud.app.testing.PlaybackServiceTearDown.stopAndSettle(
                androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            )
        }
    }


    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    /**
     * The player screen requests POST_NOTIFICATIONS on open (plan Task 3.1);
     * without the grant the system dialog covers the activity under test.
     */
    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    /** Opens book1's detail through the search screen (the default feed). */
    private fun openFirstBook() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test Book")
        composeRule.awaitTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        // Let the navigation transition finish; mid-transition both the search
        // row and the detail title are composed, breaking text assertions.
        composeRule.waitForIdle()
    }

    private fun seedEnrichment() {
        FakeHolder.enrichmentRepository.seed(
            EnrichmentRecord(
                bookKey = "LIBRIVOX:book1",
                workKey = "OL40762735W",
                title = "Test Book One",
                firstPublishYear = 1915,
                source = "openlibrary",
                confidence = EnrichmentConfidence.EXACT,
                verifiedAt = System.currentTimeMillis(),
            ),
        )
    }

    /**
     * The enrichment line renders with provenance once opted in: the linked
     * work key, the first-publish year, and the provider the match came from.
     */
    @Test
    fun enrichmentRendersWithProvenance() {
        seedEnrichment()
        runBlocking { FakeHolder.settingsRepository.setEnrichmentEnabled(true) }
        openFirstBook()
        composeRule.awaitTag(BookDetailTags.ENRICHMENT)
        composeRule.onNodeWithText("Work OL40762735W · first published 1915 · via openlibrary")
            .assertExists()
    }

    /**
     * A MISSING enrichment record never blocks playback: with the opt-in ON
     * but no record for the book, the enrichment line stays hidden and Play
     * still opens the player with working transport controls.
     */
    @Test
    fun missingEnrichmentNeverBlocksPlayback() {
        runBlocking { FakeHolder.settingsRepository.setEnrichmentEnabled(true) }
        openFirstBook()
        // No record seeded: the line stays hidden, nothing else breaks.
        composeRule.onNodeWithTag(BookDetailTags.ENRICHMENT)
            .assertDoesNotExist()

        composeRule.onNodeWithTag(BookDetailTags.PLAY).performClick()
        // The "connecting" spinner is transient (the controller can connect
        // within one frame); wait for the steady-state transport controls.
        composeRule.awaitTag(PlayerTags.PLAY_PAUSE, timeoutMs = 15_000)
    }
}
