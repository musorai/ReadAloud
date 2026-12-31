// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.performImeAction
import android.Manifest
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.rule.GrantPermissionRule
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.SourcePreference
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.settings.SettingsTags
import org.readaloud.app.ui.screens.settings.SourcePriorityTags

/**
 * E2E: settings screen (plan Phase 7, settings rows). The notification
 * permission is granted up front (M49): enabling update notifications on
 * API 33+ would otherwise stop on the system dialog mid-test.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class SettingsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    /**
     * The permission is a runtime grant on API 33+ only; on 29-32
     * GrantPermissionRule would fail, and the toggle needs no dialog there.
     */
    @get:Rule(order = 1)
    val grantNotifications: org.junit.rules.TestRule =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            org.junit.rules.TestRule { base, _ -> base }
        }

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun goToSettings() {
        composeRule.onNodeWithTag("nav.settings").performClick()
        composeRule.onNodeWithTag(SettingsTags.VERSION).assertExists()
    }

    /** D02: the provider controls live in the Discovery sources destination. */
    private fun openDiscoverySources() {
        goToSettings()
        openDiscoverySourcesFromSettings()
    }

    private fun openDiscoverySourcesFromSettings() {
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_SOURCES_ROW).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_SOURCES_ROW).performClick()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.LIBRIVOX").assertExists()
    }

    @Test
    fun allControlsRender() {
        goToSettings()
        // D02: Settings carries the Discovery sources ENTRY (acceptance
        // D02.2: an exact destination with a return path), plus its own
        // remaining controls.
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_SOURCES_ROW).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_SOURCES_ROW).assertExists()
        composeRule.onNodeWithTag("${SettingsTags.SPEED_OPTION}.1.0").assertExists()
        composeRule.onNodeWithTag("${SettingsTags.SKIP_OPTION}.30").assertExists()
        composeRule.onNodeWithTag("${SettingsTags.CACHE_OPTION}.2").assertExists()
        composeRule.onNodeWithTag(SettingsTags.AUTO_CLEANUP).assertExists()
        // The destination hosts one toggle per implemented source; the ABS
        // toggle exists but needs a configured server.
        openDiscoverySourcesFromSettings()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.LIBRIVOX").assertExists()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.INTERNET_ARCHIVE").assertExists()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.AKNINGA").assertExists()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.ABS_SERVER").assertExists()
        // Knigavuhe (provider design 2): the opt-in source has its own row.
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.KNIGAVUHE").assertExists()
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_SOURCES_ROW).assertExists()
    }

    @Test
    fun sourcePriorityEditsCategoriesAndProvidersIndependently() {
        goToSettings()
        composeRule.onNodeWithTag(SettingsTags.SOURCE_PRIORITY_ROW).performScrollTo().performClick()
        composeRule.onNodeWithTag("${SourcePriorityTags.UP}.FREE").performClick()
        val library = composeRule.onNodeWithTag("${SourcePriorityTags.ROW}.LIBRARY")
        val free = composeRule.onNodeWithTag("${SourcePriorityTags.ROW}.FREE")
        assertTrue(free.fetchSemanticsNode().boundsInRoot.top < library.fetchSemanticsNode().boundsInRoot.top)
        composeRule.onNodeWithText("Free recordings").performClick()
        val archive = composeRule.onNodeWithTag("${SourcePriorityTags.HANDLE}.INTERNET_ARCHIVE")
        val first = composeRule.onNodeWithTag("${SourcePriorityTags.ROW}.LIBRIVOX")
        val row = composeRule.onNodeWithTag("${SourcePriorityTags.ROW}.INTERNET_ARCHIVE")
        val distance = row.fetchSemanticsNode().boundsInRoot.top - first.fetchSemanticsNode().boundsInRoot.top
        archive.performTouchInput { swipe(start = center, end = center - Offset(0f, distance * 1.5f)) }
        composeRule.waitUntil(timeoutMillis = 3_000) {
            FakeHolder.settingsRepository.state.value.sourcePriority
                .providersIn(org.readaloud.app.domain.model.ListeningCategory.FREE).first() ==
                org.readaloud.app.domain.model.BookSource.INTERNET_ARCHIVE
        }
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.onNodeWithTag(SettingsTags.SOURCE_PRIORITY_ROW).assertExists()
    }

    @Test
    fun sourceTogglePersists() {
        // Default: every source enabled (empty stored list = all).
        assertTrue(FakeHolder.settingsRepository.state.value.enabledSources.isEmpty())
        openDiscoverySources()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.AKNINGA").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.AKNINGA").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.enabledSources.isNotEmpty() &&
                "AKNINGA" !in FakeHolder.settingsRepository.state.value.enabledSources
        }
        // Re-enabling everything collapses back to the empty "all enabled" default.
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.AKNINGA").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.enabledSources.isEmpty()
        }
        // The unconfigured ABS toggle stays disabled (design 4.1: discovery
        // eligibility needs a configured server).
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.ABS_SERVER").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.ABS_SERVER").assertIsNotEnabled()
    }

    @Test
    fun explicitEmptyAndReEnableRestoresOne() {
        // D02 policy row "Final provider switched off": switching off the
        // last provider persists EXPLICIT empty, the Discover screen keeps an
        // empty scope, and re-enabling ONE provider restores only that one.
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performImeAction()
        val previousResult = "${SearchTags.RESULT_ROW}.LIBRIVOX.book1"
        composeRule.awaitTag(previousResult)
        openDiscoverySources()
        // The three default (non-opt-in) sources off - AKNINGA last.
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.LIBRIVOX").performClick()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.INTERNET_ARCHIVE").performClick()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.AKNINGA").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.AKNINGA").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            val state = FakeHolder.settingsRepository.state.value
            state.enabledSources.isEmpty() &&
                state.discoverySourceMode ==
                org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT &&
                org.readaloud.app.domain.model.DiscoveryScope
                    .enabledSources(state).isEmpty()
        }
        // The destination says so (the presentation half of the policy row).
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_SOURCES_NONE).assertExists()
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(SearchTags.NO_SOURCES)
        composeRule.onNodeWithTag(previousResult).assertDoesNotExist()
        composeRule.onNodeWithTag(SearchTags.MANAGE_SOURCES).performClick()
        // Re-enabling ONE provider restores exactly that provider - the empty
        // state never falls back to the all-enabled default.
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.INTERNET_ARCHIVE").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            val state = FakeHolder.settingsRepository.state.value
            state.enabledSources == listOf("INTERNET_ARCHIVE") &&
                org.readaloud.app.domain.model.DiscoveryScope
                    .enabledSources(state) == listOf(
                    org.readaloud.app.domain.model.BookSource.INTERNET_ARCHIVE,
                )
        }
        composeRule.onNodeWithTag(SettingsTags.DISCOVERY_SOURCES_NONE).assertDoesNotExist()
    }

    @Test
    fun knigavuheOptInRoundTrip() {
        // Provider design 2: off by default. Enabling persists an explicit
        // list that survives the collapse check (review finding 5: collapsing
        // on "covers all eligible names" would switch the freshly enabled
        // opt-in source back off, because eligibleNames excludes it).
        assertTrue(FakeHolder.settingsRepository.state.value.enabledSources.isEmpty())
        // The opt-in source is NOT in the discovery scope by default.
        assertFalse(
            org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                org.readaloud.app.domain.model.BookSource.KNIGAVUHE,
                FakeHolder.settingsRepository.state.value,
            ),
        )
        openDiscoverySources()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.KNIGAVUHE").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.KNIGAVUHE").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "KNIGAVUHE" in FakeHolder.settingsRepository.state.value.enabledSources
        }
        // The stored list is explicit and holds the opt-in source; discovery
        // now includes it.
        assertTrue(
            org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                org.readaloud.app.domain.model.BookSource.KNIGAVUHE,
                FakeHolder.settingsRepository.state.value,
            ),
        )
        // Disabling removes it from the list (and the scope).
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.KNIGAVUHE").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "KNIGAVUHE" !in FakeHolder.settingsRepository.state.value.enabledSources
        }
        assertFalse(
            org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                org.readaloud.app.domain.model.BookSource.KNIGAVUHE,
                FakeHolder.settingsRepository.state.value,
            ),
        )
    }

    @Test
    fun yandexBooksOptInRoundTrip() {
        // Yandex provider design 4 (the Knigavuhe opt-in pattern, plan Y1.2):
        // off by default; enabling persists an explicit list; disabling
        // removes it from the list and the scope.
        assertFalse(
            org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                org.readaloud.app.domain.model.BookSource.YANDEX_BOOKS,
                FakeHolder.settingsRepository.state.value,
            ),
        )
        openDiscoverySources()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.YANDEX_BOOKS").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.YANDEX_BOOKS").assertExists()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.YANDEX_BOOKS").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "YANDEX_BOOKS" in FakeHolder.settingsRepository.state.value.enabledSources
        }
        assertTrue(
            org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                org.readaloud.app.domain.model.BookSource.YANDEX_BOOKS,
                FakeHolder.settingsRepository.state.value,
            ),
        )
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.YANDEX_BOOKS").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "YANDEX_BOOKS" !in FakeHolder.settingsRepository.state.value.enabledSources
        }
        assertFalse(
            org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                org.readaloud.app.domain.model.BookSource.YANDEX_BOOKS,
                FakeHolder.settingsRepository.state.value,
            ),
        )
    }

    @Test
    fun libroFmOptInRoundTrip() {
        // LIBROFM provider design 4 (the Knigavuhe/Yandex opt-in pattern):
        // off by default; enabling persists an explicit list; disabling
        // removes it from the list and the scope.
        assertFalse(
            org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                org.readaloud.app.domain.model.BookSource.LIBRO_FM,
                FakeHolder.settingsRepository.state.value,
            ),
        )
        openDiscoverySources()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.LIBRO_FM").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.LIBRO_FM").assertExists()
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.LIBRO_FM").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRO_FM" in FakeHolder.settingsRepository.state.value.enabledSources
        }
        assertTrue(
            org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                org.readaloud.app.domain.model.BookSource.LIBRO_FM,
                FakeHolder.settingsRepository.state.value,
            ),
        )
        composeRule.onNodeWithTag("${SettingsTags.SOURCE_TOGGLE}.LIBRO_FM").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            "LIBRO_FM" !in FakeHolder.settingsRepository.state.value.enabledSources
        }
        assertFalse(
            org.readaloud.app.domain.model.DiscoveryScope.isEnabled(
                org.readaloud.app.domain.model.BookSource.LIBRO_FM,
                FakeHolder.settingsRepository.state.value,
            ),
        )
    }

    @Test
    fun languageSelectionPersists() {
        // Default is all languages (empty preferred set).
        assertTrue(FakeHolder.settingsRepository.state.value.preferredLanguages.isEmpty())
        goToSettings()
        // The unconfigured ABS accordion auto-expands (setup needs attention),
        // pushing the language section below the fold: scroll it into view.
        composeRule.onNodeWithTag("${SettingsTags.LANGUAGE_OPTION}.de").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.LANGUAGE_OPTION}.de").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.preferredLanguages.contains("de")
        }
        assertEquals(listOf("de"), FakeHolder.settingsRepository.state.value.preferredLanguages)
        // Clearing returns to all languages. The clear chip only composes when a
        // language is selected, so wait for it before clicking.
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag(SettingsTags.LANGUAGE_CLEAR).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(SettingsTags.LANGUAGE_CLEAR).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.LANGUAGE_CLEAR).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.preferredLanguages.isEmpty()
        }
    }

    @Test
    fun narrationPreferencePersists() {
        goToSettings()
        // Scroll into view first (the Yandex speedSelectionPersists precedent).
        composeRule.onNodeWithTag("${SettingsTags.NARRATION_OPTION}.HUMAN_ONLY").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.NARRATION_OPTION}.HUMAN_ONLY").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.narrationPreference ==
                org.readaloud.app.domain.model.NarrationPreference.HUMAN_ONLY
        }
        assertEquals(
            org.readaloud.app.domain.model.NarrationPreference.HUMAN_ONLY,
            FakeHolder.settingsRepository.state.value.narrationPreference,
        )
    }

    @Test
    fun speedSelectionPersists() {
        goToSettings()
        // Scroll into view first.
        composeRule.onNodeWithTag("${SettingsTags.SPEED_OPTION}.2.0").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.SPEED_OPTION}.2.0").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.playbackSpeed == 2.0f
        }
    }

    @Test
    fun skipIntervalPersists() {
        goToSettings()
        // Scroll into view first.
        composeRule.onNodeWithTag("${SettingsTags.SKIP_OPTION}.10").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.SKIP_OPTION}.10").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.skipIntervalSeconds == 10
        }
    }

    @Test
    fun cacheLimitPersists() {
        goToSettings()
        composeRule.onNodeWithTag("${SettingsTags.CACHE_OPTION}.5").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.CACHE_OPTION}.5").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.cacheLimitBytes == 5_000_000_000L
        }
    }

    @Test
    fun autoCleanupTogglePersists() {
        goToSettings()
        // The settings column keeps growing; scroll the switch into view.
        composeRule.onNodeWithTag(SettingsTags.AUTO_CLEANUP).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.AUTO_CLEANUP).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            !FakeHolder.settingsRepository.state.value.autoCleanup
        }
    }

    @Test
    fun enrichmentTogglePersists() {
        // Default off; the toggle persists both directions.
        org.junit.Assert.assertFalse(FakeHolder.settingsRepository.state.value.enrichmentEnabled)
        goToSettings()
        // The enrichment row sits below the fold in the scrolling column.
        composeRule.onNodeWithTag(SettingsTags.ENRICHMENT).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.ENRICHMENT).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.enrichmentEnabled
        }
        composeRule.onNodeWithTag(SettingsTags.ENRICHMENT).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            !FakeHolder.settingsRepository.state.value.enrichmentEnabled
        }
    }

    @Test
    fun updateNotificationSettingsPersist() {
        // Default off; the master switch, per-type mutes, and digest cadence
        // all persist. The chips only compose while the master is on.
        org.junit.Assert.assertFalse(FakeHolder.settingsRepository.state.value.updateNotificationsEnabled)
        org.junit.Assert.assertEquals(
            org.readaloud.app.domain.model.UpdateDigest.OFF,
            FakeHolder.settingsRepository.state.value.updateDigest,
        )
        goToSettings()
        composeRule.onNodeWithTag(SettingsTags.UPDATE_NOTIFICATIONS).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.UPDATE_NOTIFICATIONS).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.updateNotificationsEnabled
        }
        composeRule.onNodeWithTag("${SettingsTags.MUTE_TYPE}.AUTHOR").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.MUTE_TYPE}.AUTHOR").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.mutedUpdateTypes.contains("AUTHOR")
        }
        composeRule.onNodeWithTag("${SettingsTags.DIGEST_OPTION}.DAILY").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.DIGEST_OPTION}.DAILY").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.updateDigest ==
                org.readaloud.app.domain.model.UpdateDigest.DAILY
        }
        // Master off again: state persists; the chips stop composing.
        composeRule.onNodeWithTag(SettingsTags.UPDATE_NOTIFICATIONS).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.UPDATE_NOTIFICATIONS).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            !FakeHolder.settingsRepository.state.value.updateNotificationsEnabled
        }
    }
}
