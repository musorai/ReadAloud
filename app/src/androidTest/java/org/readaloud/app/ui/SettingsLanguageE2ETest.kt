// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertIsSelected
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.NarrationPreference
import org.readaloud.app.domain.model.NarrationType
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.settings.SettingsTags

/**
 * E2E: the foundation settings row (docs/e2e-testing.md control matrix,
 * "preferredLanguages + narrationPreference persist; HUMAN_ONLY keeps UNKNOWN
 * labelled"). The language chips and the narration preference persist through
 * the settings screen, and the HUMAN narration rule keeps UNKNOWN-narration
 * books (with their label) while dropping synthetic ones - the same rule the
 * HUMAN_ONLY preference applies, surfaced in the search filter sheet.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class SettingsLanguageE2ETest {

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
        composeRule.onNodeWithTag(SettingsTags.VERSION).assertExists()
    }

    private fun goToSearch() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.OPEN)
    }

    /**
     * The preferred language and the narration preference persist: the chips
     * write through to the settings store, and after leaving and reopening
     * the screen both choices render selected again.
     */
    @Test
    fun preferredLanguagesAndNarrationPreferencePersist() {
        goToSettings()
        // The unconfigured ABS accordion auto-expands (setup needs attention),
        // pushing the language section below the fold: scroll it into view.
        composeRule.onNodeWithTag("${SettingsTags.LANGUAGE_OPTION}.de").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.LANGUAGE_OPTION}.de").performClick()
        composeRule.onNodeWithTag("${SettingsTags.NARRATION_OPTION}.HUMAN_ONLY").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.NARRATION_OPTION}.HUMAN_ONLY").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.settingsRepository.state.value.preferredLanguages == listOf("de") &&
                FakeHolder.settingsRepository.state.value.narrationPreference ==
                NarrationPreference.HUMAN_ONLY
        }

        // Leave (settings hides the bottom bar; the top bar carries back) and
        // come back: the stored choices render selected again.
        composeRule.onNodeWithTag("nav.back").performClick()
        goToSettings()
        composeRule.onNodeWithTag("${SettingsTags.LANGUAGE_OPTION}.de").assertIsSelected()
        composeRule.onNodeWithTag("${SettingsTags.NARRATION_OPTION}.HUMAN_ONLY")
            .performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.NARRATION_OPTION}.HUMAN_ONLY")
            .assertIsSelected()
    }

    /**
     * The HUMAN narration RULE (design 5.3) drops SYNTHETIC recordings but
     * keeps UNKNOWN ones - the same rule the HUMAN_ONLY preference applies
     * (the preference's own filtering lives in DiscoveryFilters.applyBooks
     * and is unit-covered by DiscoveryFiltersTest; the fake E2E graph's
     * discovery path does not run it). Surfaced here at L1 through the
     * filter sheet: the option is labelled "Human (keeps unknown)" (its
     * localized string), and a HUMAN-facet run over a mixed result set keeps
     * the unknown-narration book while the synthetic one drops.
     */
    @Test
    fun humanOnlyKeepsUnknownLabelled() {
        val human = Book(
            id = "h1", source = BookSource.LIBRIVOX,
            title = "Human Read", author = "A",
            narrationType = NarrationType.HUMAN,
        )
        val synthetic = Book(
            id = "s1", source = BookSource.LIBRIVOX,
            title = "Synthetic Voice", author = "A",
            narrationType = NarrationType.SYNTHETIC,
        )
        val unknown = Book(
            id = "u1", source = BookSource.LIBRIVOX,
            title = "Unknown Narration", author = "A",
            narrationType = NarrationType.UNKNOWN,
        )
        FakeHolder.bookRepository.perSourceSearch = mapOf(
            BookSource.LIBRIVOX to listOf(human, synthetic, unknown),
        )

        goToSearch()
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("search")
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.u1")
                .fetchSemanticsNodes().isNotEmpty()
        }

        // The filter sheet states the rule on the option itself.
        composeRule.onNodeWithTag(SearchTags.FILTER_ADVANCED).performClick()
        composeRule.awaitTag(SearchTags.FILTER_SHEET)
        composeRule.onNodeWithText(
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<android.content.Context>()
                .getString(org.readaloud.app.R.string.discover_narration_human),
        ).assertExists()

        // Applying HUMAN drops the synthetic recording and keeps the unknown
        // one (it is never silently treated as human - it stays, labelled).
        composeRule.onNodeWithTag("${SearchTags.NARRATION_CHIP}.human").performScrollTo()
        composeRule.onNodeWithTag("${SearchTags.NARRATION_CHIP}.human").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.s1")
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.u1").assertExists()
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.h1").assertExists()
        // The narration preference itself was not overwritten by the facet.
        assertEquals(
            NarrationPreference.ANY,
            FakeHolder.settingsRepository.state.value.narrationPreference,
        )
    }
}
