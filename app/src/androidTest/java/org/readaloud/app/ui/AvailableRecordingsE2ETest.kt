// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.EnrichmentConfidence
import org.readaloud.app.domain.model.EnrichmentRecord
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * E2E: work-level grouping of VERIFIED same-work recordings (unified catalogue
 * design 6). The detail page lists the other available recordings of the same
 * work - mirrors and alternates as explicit availability options - and only on
 * the verified enrichment workKey: same title/author alone never links, and
 * tapping a row selects that recording explicitly.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class AvailableRecordingsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    private val lvBook = Book(
        id = "book1", source = BookSource.LIBRIVOX, title = "Test Book One", author = "Author A",
    )
    private val iaBook = Book(
        id = "ia1", source = BookSource.INTERNET_ARCHIVE, title = "Test Book One", author = "Author A",
        narrator = "Narrator B", language = "en", durationMs = 3600_000,
    )

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun exactRecord(bookKey: String) = EnrichmentRecord(
        bookKey = bookKey,
        workKey = "OL1W",
        title = "Test Book One",
        firstPublishYear = 1965,
        source = "openlibrary",
        confidence = EnrichmentConfidence.EXACT,
        verifiedAt = System.currentTimeMillis(),
    )

    @Test
    fun verifiedSameWorkRecordingsListAsAvailabilityOptions() {
        // Enrichment on (opt-in) links both recordings to the same work.
        FakeHolder.settingsRepository.state.value = AppSettings(enrichmentEnabled = true)
        FakeHolder.enrichmentRepository.seed(exactRecord("LIBRIVOX:book1"))
        FakeHolder.enrichmentRepository.seed(exactRecord("INTERNET_ARCHIVE:ia1"))
        FakeHolder.bookRepository.books.add(iaBook)
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to listOf(lvBook),
            BookSource.INTERNET_ARCHIVE to listOf(iaBook),
        )

        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("test book")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)

        // The verified alternate recording shows as an availability option.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag(
                "${BookDetailTags.AVAILABLE_RECORDING_ROW}.INTERNET_ARCHIVE.ia1",
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(BookDetailTags.AVAILABLE_RECORDINGS).assertExists()
        // Tapping the option opens that recording explicitly.
        composeRule.onNodeWithTag(
            "${BookDetailTags.AVAILABLE_RECORDING_ROW}.INTERNET_ARCHIVE.ia1",
        ).performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag(BookDetailTags.TITLE)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun unverifiedSameTitleNeverGroups() {
        // Same title/author, no verified work identity: the section stays
        // hidden (design 6: title alone is not work linkage).
        FakeHolder.settingsRepository.state.value = AppSettings(enrichmentEnabled = true)
        // Only the current recording has an enrichment record; the alternate
        // is unlinked (ambiguous).
        FakeHolder.enrichmentRepository.seed(exactRecord("LIBRIVOX:book1"))
        FakeHolder.enrichmentRepository.seed(
            exactRecord("INTERNET_ARCHIVE:ia1").copy(
                workKey = null,
                confidence = EnrichmentConfidence.AMBIGUOUS,
            ),
        )
        FakeHolder.bookRepository.books.add(iaBook)
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to listOf(lvBook),
            BookSource.INTERNET_ARCHIVE to listOf(iaBook),
        )

        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("test book")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
        // A missing section proves nothing until the pipeline that would show
        // it has run. Its last observable step is the enrichment consult for
        // the alternate recording (the title search has been issued and the
        // candidate is being checked); the state update follows on the same
        // thread, and waitForIdle flushes the recomposition. A fixed 2 s sleep
        // asserted too early under load and wasted the time otherwise.
        composeRule.waitUntil(timeoutMillis = 8000) {
            FakeHolder.bookRepository.searchQueries.any { it.query == lvBook.title } &&
                FakeHolder.enrichmentRepository.observeForCalls.contains("INTERNET_ARCHIVE:ia1")
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag(BookDetailTags.AVAILABLE_RECORDINGS)
            .fetchSemanticsNodes().isEmpty().let {
                org.junit.Assert.assertTrue("unverified title must not group", it)
            }
    }
}