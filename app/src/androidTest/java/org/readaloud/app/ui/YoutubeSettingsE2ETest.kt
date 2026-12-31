// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.settings.SettingsTags

/** YouTube source opt-in row + separate ABS-copy opt-in switch (default OFF). */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class YoutubeSettingsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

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

    @Test
    fun youtubeOptInAndSeparateAbsCopyOptIn() {
        composeRule.onNodeWithTag("nav.settings").performClick()
        composeRule.awaitTag(SettingsTags.VERSION)
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_SOURCES_ROW).performScrollTo().performClick()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.LIBRIVOX").assertExists()

        val ytTag = "${SettingsTags.SOURCE_TOGGLE}.YOUTUBE"
        val copyTag = "${SettingsTags.SOURCE_TOGGLE}.YOUTUBE_COPY_TO_ABS"

        composeRule.onNodeWithTag(ytTag).performScrollTo().assertIsOff()
        assertFalse(DiscoveryScope.isEnabled(BookSource.YOUTUBE, FakeHolder.settingsRepository.state.value))

        // Copy-to-ABS switch is disabled until an ABS server is configured; never enabled by default.
        composeRule.onNodeWithTag(copyTag).performScrollTo().assertIsNotEnabled()
        assertFalse(FakeHolder.settingsRepository.state.value.youtubeCopyToServerEnabled)
        composeRule.onNodeWithText("YouTube Terms apply", substring = true).assertExists()

        // Enable YouTube source via its toggle:
        composeRule.onNodeWithTag(ytTag).performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            DiscoveryScope.isEnabled(BookSource.YOUTUBE, FakeHolder.settingsRepository.state.value)
        }
        composeRule.onNodeWithTag(ytTag).assertIsOn()

        // Configure an ABS URL (no network needed for switch enablement):
        composeRule.runOnUiThread {
            FakeHolder.settingsRepository.state.value =
                FakeHolder.settingsRepository.state.value.copy(absUrl = "http://127.0.0.1:1")
        }
        composeRule.onNodeWithTag(copyTag).performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag(copyTag).assertIsOff()
        composeRule.onNodeWithTag(copyTag).performClick()
        composeRule.waitUntil(5_000) {
            FakeHolder.settingsRepository.state.value.youtubeCopyToServerEnabled
        }
        composeRule.onNodeWithTag(copyTag).assertIsOn()

        // Turning YouTube source off leaves source scope clean and collapse-safe:
        composeRule.onNodeWithTag(ytTag).performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            !DiscoveryScope.isEnabled(BookSource.YOUTUBE, FakeHolder.settingsRepository.state.value)
        }
        assertTrue(!DiscoveryScope.isEnabled(BookSource.YOUTUBE, FakeHolder.settingsRepository.state.value))
    }
}
