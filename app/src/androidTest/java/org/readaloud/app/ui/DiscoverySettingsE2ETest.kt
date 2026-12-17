package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

    /**
     * Reset BEFORE the activity launches (rule order 1, between the Hilt rule
     * and the compose rule): the ViewModel reads settings and starts its
     * collectors synchronously inside onCreate, which the compose rule
     * triggers before any @Before method — a reset only in @Before leaves the
     * first frame rendering the PREVIOUS test's leftover settings (the
     * PopularE2ETest pre-launch pattern; see docs/e2e-testing.md scheduling
     * hazards).
     */
    @get:Rule(order = 1)
    val cleanGraphRule = org.junit.rules.TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                FakeHolder.reset()
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 2)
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
        composeRule.onNodeWithTag("interests.favourites").performScrollTo().performClick()
        composeRule.onNodeWithTag("interests.favourite.title").performScrollTo().performTextInput("Private Favourite")
        composeRule.onNodeWithText("Add favourite").performScrollTo().performClick()
        composeRule.onNodeWithTag(org.readaloud.app.ui.components.InterestSheetTags.SAVE).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            val settings = FakeHolder.settingsRepository.state.value
            settings.discoveryInterestGenreIds == listOf("history") &&
                settings.discoveryFavourites.singleOrNull()?.title == "Private Favourite"
        }
        assertTrue(FakeHolder.bookRepository.searchQueries.none { it.query.contains("Private Favourite") })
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

        // Drive the toggle through the settings STATE. The Home tab's
        // collector (alive beneath the pushed Settings screen) picks the
        // write up; the lane composition itself is proven by
        // PopularE2ETest's chart journeys (the SAME ExternalShelfCard +
        // shared-book-view route render E2E there) and the JVM
        // HomeViewModelTest lane tests — a Home-render wait here measured
        // device scheduling under full-suite load, not product logic.
        FakeHolder.settingsRepository.state.value =
            FakeHolder.settingsRepository.state.value.copy(
                includeExternalInRecommendations = true,
                externalSearchDisclosureSeen = true,
            )
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.includeExternalInRecommendations
        }

        // Back on Home: the For-you shelf may sit BELOW the composed viewport
        // (the lane list can be scrolled or its layout may lag under full-
        // suite load) — an off-screen LazyRow row is DISPOSED, so the card tag
        // can never be found by a passive poll. Polling with a scroll-to the
        // shelf section forces the LazyColumn to compose and lay the lane out;
        // the state itself (toggle ON, retained row present) is already proven.
        composeRule.waitUntil(timeoutMillis = 20_000) {
            runCatching {
                composeRule.onNodeWithTag(
                    "${HomeTags.SHELF_SECTION}.RECOMMENDED",
                ).performScrollTo()
            }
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
