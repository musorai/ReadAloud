package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.MetadataAvailability
import org.readaloud.app.domain.model.MetadataWork
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.work.WorkTags

/**
 * E2E: expanded discovery (unified catalogue design 5.4). The expansion is
 * always an explicit per-query action: the one-time disclosure on first use,
 * the personal-scope confirmation, available-first results with a distinct
 * metadata-only section, and a work page with no playback affordances.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class ExpandedDiscoveryE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val notificationPermission = NotificationPermissionRule()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun goToDiscover() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
    }

    private fun search(text: String) {
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput(text)
    }

    private fun seedWorks() {
        FakeHolder.expandedDiscoveryRepository.works = listOf(
            MetadataWork(
                workKey = "OL1W",
                title = "Dune Archive Edition",
                author = "Herbert",
                firstPublishYear = 1965,
                provider = MetadataWork.PROVIDER_OPEN_LIBRARY,
                availability = MetadataAvailability.NONE_IN_SOURCES,
            ),
        )
    }

    private fun waitWorkRow() {
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.EXPANDED_WORK}.OL1W")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun firstExpandedUseShowsDisclosureOnce() {
        // Design 5.4 + owner decision (per-query consent): the first expansion
        // shows the one-time disclosure; later expansions do not repeat it.
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to listOf(
                Book(id = "lv1", source = BookSource.LIBRIVOX, title = "Dune", author = "Herbert"),
            ),
        )
        seedWorks()
        goToDiscover()
        search("dune")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.lv1")
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED").performClick()
        // The disclosure gates the very first expansion.
        composeRule.awaitTag(SearchTags.DISCLOSURE_DIALOG)
        assertTrue(FakeHolder.expandedDiscoveryRepository.calls.isEmpty())
        composeRule.onNodeWithTag(SearchTags.DISCLOSURE_ACCEPT).performClick()
        waitWorkRow()
        // Available recordings stay first; the metadata work lives in its
        // distinct section.
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.lv1").assertExists()
        composeRule.onNodeWithTag(SearchTags.EXPANDED_SECTION).assertExists()
        assertEquals(1, FakeHolder.expandedDiscoveryRepository.calls.size)
        assertEquals(false, FakeHolder.expandedDiscoveryRepository.calls[0].third)

        // One action back: the metadata-only results are removed.
        composeRule.onNodeWithTag("${SearchTags.EXPAND_MODE_CHIP}.AVAILABLE").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag(SearchTags.EXPANDED_SECTION)
                .fetchSemanticsNodes().isEmpty()
        }

        // Second expansion: no disclosure again (consent recorded), and the
        // query and results are preserved across the mode switch.
        composeRule.onNodeWithTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED").performClick()
        composeRule.onAllNodesWithTag(SearchTags.DISCLOSURE_DIALOG)
            .fetchSemanticsNodes().isEmpty().let { assertTrue("no repeat disclosure", it) }
        waitWorkRow()
    }

    @Test
    fun noMatchOffersTheExpandAction() {
        // Design 5.4: the expand action is readily discoverable in the
        // no-match state; it is never taken automatically.
        FakeHolder.bookRepository.perSourceSearch = emptyMap()
        seedWorks()
        goToDiscover()
        search("zzz-nothing")
        composeRule.awaitTag(SearchTags.EMPTY_TEXT)
        composeRule.onNodeWithTag(SearchTags.EXPAND_ACTION).performClick()
        composeRule.awaitTag(SearchTags.DISCLOSURE_DIALOG)
        composeRule.onNodeWithTag(SearchTags.DISCLOSURE_ACCEPT).performClick()
        waitWorkRow()
    }

    /**
     * F7.10 (M38) route round trip: a work whose title carries "+", "%", "/"
     * and Cyrillic survives createRoute's Uri.encode and Navigation's single
     * argument decode verbatim - no form-encoding "+"-to-space corruption,
     * no second-decode throw on the trailing "%".
     */
    @Test
    fun workRouteRoundTripsSpecialCharacters() {
        val nastyTitle = "Тест+50% / Часть 1"
        val searchResult = Book(
            id = "route-search-result",
            source = BookSource.LIBRIVOX,
            title = "Route fixture recording",
            author = "Fixture author",
        )
        FakeHolder.bookRepository.perSourceSearch = mapOf(searchResult.source to listOf(searchResult))
        FakeHolder.expandedDiscoveryRepository.works = listOf(
            MetadataWork(
                workKey = "OLNASTY",
                title = nastyTitle,
                author = "A+B 100%",
                firstPublishYear = 1999,
                provider = MetadataWork.PROVIDER_OPEN_LIBRARY,
                availability = MetadataAvailability.NONE_IN_SOURCES,
            ),
        )
        FakeHolder.settingsRepository.state.value = AppSettings(expansionDisclosureAccepted = true)
        goToDiscover()
        search("nasty")
        // Wait for the typed search to settle before expanding. The default browse
        // list can remain visible while the search is still debouncing.
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.${searchResult.source}.${searchResult.id}")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.EXPANDED_WORK}.OLNASTY")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.EXPANDED_WORK}.OLNASTY").performClick()
        composeRule.awaitTag(WorkTags.TITLE)
        composeRule.onNodeWithText(nastyTitle).assertExists()
    }

    @Test
    fun workPageCarriesNoPlaybackAffordances() {
        FakeHolder.bookRepository.perSourceSearch = emptyMap()
        seedWorks()
        goToDiscover()
        search("dune")
        composeRule.onNodeWithTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED").performClick()
        composeRule.awaitTag(SearchTags.DISCLOSURE_DIALOG)
        composeRule.onNodeWithTag(SearchTags.DISCLOSURE_ACCEPT).performClick()
        waitWorkRow()

        composeRule.onNodeWithTag("${SearchTags.EXPANDED_WORK}.OL1W").performClick()
        // The metadata-only work page: identity, provenance and the explicit
        // no-play statement; the availability check answers "none in sources".
        composeRule.awaitTag(WorkTags.TITLE)
        composeRule.onNodeWithText("Dune Archive Edition").assertExists()
        composeRule.onNodeWithTag(WorkTags.PROVENANCE).assertExists()
        composeRule.onNodeWithTag(WorkTags.NO_PLAY_NOTICE).assertExists()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag(WorkTags.AVAILABILITY)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("No recording found in your enabled sources.").assertExists()
    }

    @Test
    fun personalScopeRequiresExplicitConfirmation() {
        // Design 5.4: a personal-only scope never silently becomes a public
        // bibliographic search; the confirmation gates the request.
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = "http://abs.example",
            absLibraryId = "lib1",
            enabledSources = listOf("ABS_SERVER"),
            expansionDisclosureAccepted = true,
        )
        goToDiscover()
        search("dune")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.EXPAND_MODE_CHIP}.AVAILABLE")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED").performClick()
        composeRule.awaitTag(SearchTags.PRIVATE_DIALOG)
        assertTrue("no external request without confirmation",
            FakeHolder.expandedDiscoveryRepository.calls.isEmpty())
        composeRule.onNodeWithTag(SearchTags.PRIVATE_DISMISS).performClick()
        // Dismissing keeps the listener on available-only results.
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${SearchTags.EXPAND_MODE_CHIP}.AVAILABLE")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun workPageTracksAvailabilityExplicitly() {
        // Design 5.4: tracking is an explicit action on the work page; it
        // stores the work identity (the scanner's bounded recheck later
        // surfaces a deduplicated availability update).
        FakeHolder.bookRepository.perSourceSearch = emptyMap()
        seedWorks()
        goToDiscover()
        search("dune")
        composeRule.onNodeWithTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED").performClick()
        composeRule.awaitTag(SearchTags.DISCLOSURE_DIALOG)
        composeRule.onNodeWithTag(SearchTags.DISCLOSURE_ACCEPT).performClick()
        waitWorkRow()
        composeRule.onNodeWithTag("${SearchTags.EXPANDED_WORK}.OL1W").performClick()
        composeRule.awaitTag(WorkTags.TITLE)

        composeRule.onNodeWithText("Track availability").assertExists()
        composeRule.onNodeWithTag(WorkTags.TRACK).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            runBlocking { FakeHolder.trackedWorkRepository.get("OL1W") != null }
        }
        composeRule.onNodeWithText("Untrack").assertExists()
        composeRule.onNodeWithTag(WorkTags.TRACK).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            runBlocking { FakeHolder.trackedWorkRepository.get("OL1W") == null }
        }
        composeRule.onNodeWithText("Track availability").assertExists()
    }

    @Test
    fun metadataFailureRetainsRecordingResults() {
        // Design 5.4: an unavailable metadata service never blanks the
        // successful recording results; a partial-coverage note appears.
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to listOf(
                Book(id = "lv1", source = BookSource.LIBRIVOX, title = "Dune", author = "Herbert"),
            ),
        )
        FakeHolder.expandedDiscoveryRepository.throwOnCall = java.io.IOException("offline")
        FakeHolder.settingsRepository.state.value = AppSettings(
            expansionDisclosureAccepted = true,
        )
        goToDiscover()
        search("dune")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.lv1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED").performClick()
        composeRule.awaitTag(SearchTags.EXPANDED_FAILURE)
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.lv1").assertExists()
    }
}