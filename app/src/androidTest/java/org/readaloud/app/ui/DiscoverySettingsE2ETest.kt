// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
        // Close the soft keyboard left open by text input before tapping Save at
        // the bottom of the sheet (otherwise touch clicks land on the IME window).
        val ui = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        fun imeShown(): Boolean {
            val dump = android.os.ParcelFileDescriptor.AutoCloseInputStream(
                ui.executeShellCommand("dumpsys input_method"),
            ).bufferedReader().use { it.readText() }
            return dump.contains("mInputShown=true")
        }
        repeat(3) {
            if (imeShown()) {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    ui.executeShellCommand("input keyevent 4"),
                ).use { it.readBytes() }
                composeRule.waitForIdle()
                Thread.sleep(400)
            }
        }
        composeRule.onNodeWithTag(org.readaloud.app.ui.components.InterestSheetTags.SAVE)
            .performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            val settings = FakeHolder.settingsRepository.state.value
            settings.discoveryInterestGenreIds == listOf("history") &&
                settings.discoveryFavourites.singleOrNull()?.title == "Private Favourite"
        }
        assertTrue(FakeHolder.bookRepository.searchQueries.none { it.query.contains("Private Favourite") })
        assertTrue(FakeHolder.settingsRepository.state.value.discoveryInterestSetupDone)
    }

    @Test
    fun privateServerSetupTestsWithoutUploadingAndCanDisconnectAfterReopening() {
        okhttp3.mockwebserver.MockWebServer().use { server ->
            server.start()
            repeat(2) { server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(404)) }
            goToSettings()
            fun openServer() {
                composeRule.onNodeWithTag("settings.backup").performScrollTo().performClick()
                composeRule.awaitTag("backup.webdav")
                composeRule.onNodeWithTag("backup.webdav").performScrollTo().performClick()
            }
            openServer()
            composeRule.onNodeWithTag("backup.endpoint").performScrollTo()
                .performTextInput(server.url("/my-library.backup").toString())
            composeRule.onNodeWithTag("backup.test").performScrollTo().performClick()
            composeRule.awaitTag("backup.status")
            assertEquals("GET", server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)?.method)
            composeRule.onNodeWithTag("backup.sync").assertDoesNotExist()
            composeRule.onNodeWithTag("backup.enable").performScrollTo().performClick()
            composeRule.awaitTag("backup.disconnect")
            assertEquals("GET", server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)?.method)
            composeRule.onNodeWithTag("nav.back").performClick()
            openServer()
            composeRule.awaitTag("backup.disconnect")
            composeRule.onNodeWithTag("backup.disconnect").performScrollTo().performClick()
            composeRule.awaitTag("backup.enable")
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun submittedProviderTogglesAreIndependentOfCharts() {
        goToSettings()
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_SOURCES_ROW).performScrollTo().performClick()
        val audible = "${SettingsTags.SOURCE_TOGGLE}.AUDIBLE"
        composeRule.awaitTag(audible)
        composeRule.onNodeWithTag(audible).performScrollTo().performClick()
        composeRule.waitUntil(5000) {
            FakeHolder.settingsRepository.state.value.searchProviders.singleOrNull()?.name == "APPLE_BOOKS"
        }
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.APPLE_BOOKS").performScrollTo().performClick()
        composeRule.waitUntil(5000) { FakeHolder.settingsRepository.state.value.searchProviders.isEmpty() }
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.AUDIBLE_CHARTS").assertExists()
        assertTrue(FakeHolder.settingsRepository.state.value.searchExternalServices)
    }

    @Test
    fun mixedModeDoesNotRecommendPreviousSearchesWithoutAnotherSignal() {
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

        FakeHolder.settingsRepository.state.value =
            FakeHolder.settingsRepository.state.value.copy(
                discoveryStorefront = "US",
                includeExternalInRecommendations = true,
                externalSearchDisclosureSeen = true,
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("${HomeTags.CARD}.DISCOVERY_PROFILE.default-balanced.EXT.AUDIBLE.B000DUNE").assertDoesNotExist()
        assertEquals(requestsBefore, FakeHolder.scriptedExternalCatalog.requests.size)
    }
}
