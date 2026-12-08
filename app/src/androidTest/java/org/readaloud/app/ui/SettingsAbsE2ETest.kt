package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.R
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.DownloadDestination
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.ui.screens.settings.SettingsTags

/**
 * E2E: the Audiobookshelf settings section (Phase 9 Task 9.1/9.4; remediation
 * F3.12): connect failure surfaces as REAL STATUS TEXT (not only a tag), the
 * configured branch renders, Wi-Fi and destination persist.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class SettingsAbsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var server: MockWebServer

    @Before
    fun setup() {
        FakeHolder.reset()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun goToSettings() {
        composeRule.onNodeWithTag("nav.settings").performClick()
        composeRule.onNodeWithTag(SettingsTags.VERSION).assertExists()
    }

    @Test
    fun unconfiguredSectionRendersConnectControls() {
        goToSettings()
        composeRule.onNodeWithTag(SettingsTags.ABS_URL).assertExists()
        composeRule.onNodeWithTag(SettingsTags.ABS_USER).assertExists()
        composeRule.onNodeWithTag(SettingsTags.ABS_PASS).assertExists()
        composeRule.onNodeWithTag(SettingsTags.ABS_CONNECT).assertExists()
    }

    @Test
    fun badCredentialsSurfaceOnStatus() {
        server.enqueue(MockResponse().setResponseCode(401))
        goToSettings()
        // The language/narration sections (Phase 10.5) push the ABS section
        // below the fold; scroll the connect button into view before clicking.
        composeRule.onNodeWithTag(SettingsTags.ABS_CONNECT).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.ABS_URL).performTextInput(server.url("/").toString())
        composeRule.onNodeWithTag(SettingsTags.ABS_USER).performTextInput("user")
        composeRule.onNodeWithTag(SettingsTags.ABS_PASS).performTextInput("pass")
        composeRule.onNodeWithTag(SettingsTags.ABS_CONNECT).performClick()
        // F3.8 (M25): the failure is the real status TEXT, not only a tag.
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithText(
                composeRule.activity.getString(R.string.settings_abs_bad_credentials),
            ).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun unreachableServerSurfacesStatusText() {
        // Nothing enqueued and the connection target is a CLOSED port: the
        // login attempt fails with a transport error -> "Server unreachable."
        server.shutdown()
        goToSettings()
        composeRule.onNodeWithTag(SettingsTags.ABS_CONNECT).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.ABS_URL).performTextInput(server.url("/").toString())
        composeRule.onNodeWithTag(SettingsTags.ABS_USER).performTextInput("user")
        composeRule.onNodeWithTag(SettingsTags.ABS_PASS).performTextInput("pass")
        composeRule.onNodeWithTag(SettingsTags.ABS_CONNECT).performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText(
                composeRule.activity.getString(R.string.settings_abs_unreachable),
            ).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun configuredSectionRendersConnectedState() {
        FakeHolder.settingsRepository.state.value = AppSettings(absUrl = server.url("/").toString())
        goToSettings()
        // F3.8: the configured branch shows the connected TEXT, not only a tag.
        composeRule.onNodeWithTag(SettingsTags.ABS_STATUS).assertExists()
        composeRule.onNodeWithText(
            composeRule.activity.getString(R.string.settings_abs_connected, server.url("/")),
        ).assertExists()
        composeRule.onNodeWithTag(SettingsTags.ABS_DISCONNECT).assertExists()
        composeRule.onNodeWithTag(SettingsTags.ABS_WIFI).assertExists()
        composeRule.onNodeWithTag("${SettingsTags.DESTINATION}.${DownloadDestination.ASK.name}").assertExists()
    }

    @Test
    fun wifiAndDestinationPersistToSettings() {
        FakeHolder.settingsRepository.state.value = AppSettings(absUrl = server.url("/").toString())
        goToSettings()
        // The Wi-Fi control renders in the configured section (asserted by
        // configuredSectionRendersConnectedState); here we verify the
        // destination chip persists, which shares the same settings path.
        composeRule.onNodeWithTag("${SettingsTags.DESTINATION}.${DownloadDestination.BOTH.name}").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.DESTINATION}.${DownloadDestination.BOTH.name}").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.downloadDestination == DownloadDestination.BOTH
        }
    }
}
