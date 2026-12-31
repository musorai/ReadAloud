// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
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
import org.readaloud.app.MainActivity
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.awaitTagGone
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * The external submitted-search journeys (discovery design section 3; plan
 * groups E06/E07/E08/E09): the first-submission disclosure holds the external
 * call until answered, Connected only persists off, dismissal re-offers, the
 * per-query scope chip cancels/restores, partial failure retries, and NO
 * path ever queries external providers except an explicit submission.
 * Everything runs against the scripted in-graph provider — zero network.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DiscoverySearchE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun goToSearch() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
    }

    private fun submit(query: String) {
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput(query)
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
    }

    @Test
    fun disablingStorefrontWhileWaitingDropsTheReplyAndDoesNotResubmit() {
        val provider = FakeHolder.scriptedExternalCatalog
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        provider.gate = gate
        goToSearch()
        openSearchFieldAndType()
        submit()
        composeRule.awaitTag(SearchTags.EXTERNAL_DISCLOSURE)
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ACCEPT).performClick()
        composeRule.waitUntil(5000) { provider.requests.size == 1 }
        val settings = FakeHolder.settingsRepository
        val audible = org.readaloud.app.domain.model.ExternalProviderId.AUDIBLE
        kotlinx.coroutines.runBlocking { settings.setSearchProvider(audible, false) }
        composeRule.waitForIdle()
        gate.complete(Unit)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ROW).assertDoesNotExist()
        kotlinx.coroutines.runBlocking { settings.setSearchProvider(audible, true) }
        composeRule.waitForIdle()
        assertEquals(1, provider.requests.size)
        submitSecondQuery()
        composeRule.awaitTag(SearchTags.EXTERNAL_ROW)
        kotlinx.coroutines.runBlocking { settings.setSearchProvider(audible, false) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ROW).assertDoesNotExist()
    }

    @Test
    fun typingNeverQueriesExternalProviders() {
        goToSearch()
        openSearchFieldAndType()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("dune")
        // The debounced connected search runs (the fake records it); the
        // external provider receives NOTHING.
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.bookRepository.lastSearchQuery?.query == "dune"
        }
        assertTrue(FakeHolder.scriptedExternalCatalog.requests.isEmpty())
    }

    @Test
    fun firstSubmissionShowsTheDisclosureAndHoldsTheExternalQuery() {
        goToSearch()
        openSearchFieldAndType()
        submit()
        // The inline notice is up and the external provider is UNTOUCHED.
        composeRule.awaitTag(SearchTags.EXTERNAL_DISCLOSURE)
        assertTrue(FakeHolder.scriptedExternalCatalog.requests.isEmpty())

        // Accept: the held query starts for THIS submission and later ones.
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ACCEPT).performClick()
        composeRule.awaitTag(SearchTags.EXTERNAL_ROW)
        assertEquals(listOf("dune" to "US"), FakeHolder.scriptedExternalCatalog.requests)
        // The row carries the attributed rating from the scripted listing.
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ROW).assertExists()
    }

    @Test
    fun connectedOnlyChoiceTurnsTheGlobalSwitchOffAndSendsNothing() {
        goToSearch()
        openSearchFieldAndType()
        submit()
        composeRule.awaitTag(SearchTags.EXTERNAL_DISCLOSURE)
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_CONNECTED_ONLY_CHOICE).performClick()

        assertTrue(FakeHolder.settingsRepository.state.value.searchExternalServices.not())

        // A later submission does NOT query external providers.
        submitSecondQuery()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.bookRepository.lastSearchQuery?.query == "second query"
        }
        assertTrue(FakeHolder.scriptedExternalCatalog.requests.isEmpty())
    }

    @Test
    fun dismissalReoffersWithoutRecordingAChoice() {
        goToSearch()
        openSearchFieldAndType()
        submit()
        composeRule.awaitTag(SearchTags.EXTERNAL_DISCLOSURE)
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_DISMISS).performClick()

        assertTrue(FakeHolder.scriptedExternalCatalog.requests.isEmpty())
        assertTrue(FakeHolder.settingsRepository.state.value.externalSearchDisclosureSeen.not())

        // The next submission re-offers (no decision was recorded).
        submitSecondQuery()
        composeRule.awaitTag(SearchTags.EXTERNAL_DISCLOSURE)
        assertTrue(FakeHolder.scriptedExternalCatalog.requests.isEmpty())
    }

    @Test
    fun scopeChipCancelsAndRestoresTheExternalColumn() {
        goToSearch()
        openSearchFieldAndType()
        submit()
        composeRule.awaitTag(SearchTags.EXTERNAL_DISCLOSURE)
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ACCEPT).performClick()
        composeRule.awaitTag(SearchTags.EXTERNAL_ROW)
        assertEquals(1, FakeHolder.scriptedExternalCatalog.requests.size)

        // Connected only: the per-query chip drops the external rows without
        // another request.
        composeRule.onAllNodesWithTag(SearchTags.EXTERNAL_SCOPE_CHIP)[1].performClick()
        composeRule.awaitTagGone(SearchTags.EXTERNAL_ROW)
        assertEquals(1, FakeHolder.scriptedExternalCatalog.requests.size)

        // All sources restores the rows for the same query: the restore
        // re-runs the stream for the active generation (the no-match
        // negative cache does not apply to a matches page).
        composeRule.onAllNodesWithTag(SearchTags.EXTERNAL_SCOPE_CHIP)[0].performClick()
        composeRule.awaitTag(SearchTags.EXTERNAL_ROW)
        assertEquals(2, FakeHolder.scriptedExternalCatalog.requests.size)
    }

    @Test
    fun partialFailureNamesItselfAndRetryRecovers() {
        FakeHolder.scriptedExternalCatalog.failNext = true
        goToSearch()
        openSearchFieldAndType()
        submit()
        composeRule.awaitTag(SearchTags.EXTERNAL_DISCLOSURE)
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_ACCEPT).performClick()
        composeRule.awaitTag(SearchTags.EXTERNAL_PARTIAL)
        assertEquals(1, FakeHolder.scriptedExternalCatalog.requests.size)

        // Retry: the scripted outage is over; the offer lands.
        composeRule.onNodeWithTag(SearchTags.EXTERNAL_RETRY).performClick()
        composeRule.awaitTag(SearchTags.EXTERNAL_ROW)
        assertEquals(2, FakeHolder.scriptedExternalCatalog.requests.size)
    }

    private fun openSearchFieldAndType() {
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
    }

    private fun submit() {
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("dune")
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
    }

    private fun submitSecondQuery() {
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextClearance()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("second query")
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
    }
}
