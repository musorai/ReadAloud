package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.settings.SettingsTags

/**
 * The Settings→Discovery section (discovery design "Settings and migration";
 * plan group E06/E03 settings surface): the switches and marketplace persist
 * through the store, the interests editor saves from Settings, and toggling
 * mixed mode on makes retained external listings appear in the For-you lane —
 * WITHOUT any new external request (the observation store is the only source).
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DiscoverySettingsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun goToSettings() {
        composeRule.onNodeWithTag("nav.settings").performClick()
        composeRule.awaitTag(SettingsTags.VERSION)
    }

    private fun searchExternalSwitch() =
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_SEARCH_EXTERNAL)

    private fun externalInRecsSwitch() =
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_EXTERNAL_IN_RECS)

    @Test
    fun searchExternalSwitchPersistsTheChoice() {
        goToSettings()
        searchExternalSwitch().performScrollTo()
        // Default ON (the disclosure gates the first submission).
        assertTrue(FakeHolder.settingsRepository.state.value.searchExternalServices)
        searchExternalSwitch().performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.searchExternalServices.not()
        }
        searchExternalSwitch().performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.searchExternalServices
        }
    }

    @Test
    fun storefrontChipPersistsTheMarketplace() {
        goToSettings()
        composeRule.onNodeWithTag("${SettingsTags.DISCOVERY_STOREFRONT}.US").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.DISCOVERY_STOREFRONT}.US").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.discoveryStorefront == "US"
        }
        composeRule.onNodeWithTag("${SettingsTags.DISCOVERY_STOREFRONT}.AUTO").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.discoveryStorefront == "AUTO"
        }
    }

    @Test
    fun editInterestsSavesCanonicalIdsFromSettings() {
        goToSettings()
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_EDIT_INTERESTS).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_EDIT_INTERESTS).performClick()
        composeRule.awaitTag(org.readaloud.app.ui.components.InterestSheetTags.SHEET)
        composeRule.onNodeWithTag(
            org.readaloud.app.ui.components.InterestSheetTags.CHIP + ".history",
        ).performClick()
        composeRule.onNodeWithTag(org.readaloud.app.ui.components.InterestSheetTags.SAVE).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.discoveryInterestGenreIds == listOf("history")
        }
        assertTrue(FakeHolder.settingsRepository.state.value.discoveryInterestSetupDone)
    }

    @Test
    fun mixedModeSurfacesRetainedExternalListingsInTheForYouLane() {
        // The retained observation is the ONLY external source: seed it, then
        // flip mixed mode on. NO external request may fire.
        kotlinx.coroutines.runBlocking {
            FakeHolder.database.providerObservationDao().upsert(
                org.readaloud.app.data.local.db.entity.ProviderObservationEntity(
                    providerId = "AUDIBLE", market = "US", entityKind = "LISTING",
                    entityId = "B000DUNE",
                    payloadJson = """{"title":"Dune","author":"Frank Herbert","detailUrl":"https://www.audible.com/pd/B000DUNE"}""",
                    observedAt = 1000, expiresAt = Long.MAX_VALUE, matcherVersion = null,
                ),
            )
        }
        val requestsBefore = FakeHolder.scriptedExternalCatalog.requests.size

        goToSettings()
        externalInRecsSwitch().performScrollTo()
        externalInRecsSwitch().performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.includeExternalInRecommendations
        }

        // Back to Home: Settings is a PUSHED screen (no bottom bar), so pop
        // it through the tagged up-arrow — the Home tab's collector has the
        // mixed-mode state and recomposes with the external card.
        composeRule.awaitTag("nav.back")
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag(
                "${HomeTags.CARD}.RECOMMENDED.EXT.AUDIBLE.B000DUNE",
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodesWithTag(
            "${HomeTags.CARD}.RECOMMENDED.EXT.AUDIBLE.B000DUNE",
        )[0].performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.discovery.DiscoveryBookTags.TITLE)

        // Privacy: the mixed-mode path made NO external request.
        assertEquals(requestsBefore, FakeHolder.scriptedExternalCatalog.requests.size)
    }
}
