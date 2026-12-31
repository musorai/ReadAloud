// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.NotificationPermissionRule
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.scrollToHomeShelf
import org.readaloud.app.ui.screens.downloads.DownloadsTags
import org.readaloud.app.ui.screens.library.LibraryTags
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.settings.SettingsTags

/**
 * E2E: bottom navigation and settings route (Phase 8).
 *
 * Includes regression tests for the two reproduced navigation bugs:
 * 1. Search tab (start destination) was a dead tap from book detail
 * 2. Search tab from Settings resurrected a stale screen
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class NavigationE2ETest {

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

    @Test
    fun startsOnHomeScreen() {
        composeRule.awaitTag("nav.home")
        // Phase 11 shelf Home: the discovery lane (Balanced) renders on
        // start. The old hero card and "nothing playing" empty state are gone.
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag(
            "${org.readaloud.app.ui.screens.home.HomeTags.SHELF_SECTION}.DISCOVERY_PROFILE.default-balanced",
        )
    }

    @Test
    fun bottomNavSwitchesToSearchAndLibrary() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.onNodeWithTag(SearchTags.OPEN).assertExists()

        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.TAB_ALL).assertExists()
    }

    @Test
    fun settingsOpensAndBackReturns() {
        composeRule.onNodeWithTag("nav.settings").performClick()
        composeRule.onNodeWithTag(SettingsTags.VERSION).assertExists()
        // Bottom bar is hidden on settings
        composeRule.onNodeWithTag("nav.search").assertDoesNotExist()
        composeRule.onNodeWithTag("nav.back").performClick()
        // Back on Home: the discovery lane renders (the old hero empty state is gone).
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag(
            "${org.readaloud.app.ui.screens.home.HomeTags.SHELF_SECTION}.DISCOVERY_PROFILE.default-balanced",
        )
    }

    /**
     * REGRESSION (bug 1): tapping the Search tab while a book detail is open
     * used to be a dead tap - the detail stayed. Now it must land on search.
     */
    @Test
    fun regressionSearchTabFromBookDetailLandsOnSearch() {
        openBookFromSearch()
        // Sanity: we are on detail
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE).assertExists()
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.onNodeWithTag(SearchTags.OPEN).assertExists()
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE).assertDoesNotExist()
    }

    /**
     * REGRESSION (bug 2): search -> book -> library tab -> settings -> search
     * used to resurrect the stale book detail. Now it must land on search.
     */
    @Test
    fun regressionSearchTabFromSettingsAfterDetailLandsOnSearch() {
        openBookFromSearch()
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.TAB_ALL).assertExists()
        composeRule.onNodeWithTag("nav.settings").performClick()
        composeRule.onNodeWithTag(SettingsTags.VERSION).assertExists()
        composeRule.onNodeWithTag("nav.back").performClick() // back to library
        // Reopen the exact stale scenario: from library, open search, book, then settings, then search
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.onNodeWithTag(SearchTags.OPEN).assertExists()
        openBookFromSearch()
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE).assertExists()
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag("nav.settings").performClick()
        composeRule.onNodeWithTag(SettingsTags.VERSION).assertExists()
        // The critical tap: search tab from settings while a book is buried in the stack
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.onNodeWithTag(SearchTags.OPEN).assertExists()
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE).assertDoesNotExist()
    }

    /** Tapping the current tab's neighbor and returning keeps the search query. */
    @Test
    fun searchQuerySurvivesTabSwitch() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.onNodeWithTag(SearchTags.OPEN).performClick()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test")
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.bookRepository.lastSearchQuery?.query == "Test"
        }
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.TAB_ALL).assertExists()
        composeRule.onNodeWithTag("nav.search").performClick()
        // Activity-scoped ViewModel: the query text is still in the field
        composeRule.onNodeWithText("Test").assertExists()
    }

    /** Downloads tab is gone from the bottom bar; management lives in Library. */
    @Test
    fun downloadsManagementLivesInLibraryTab() {
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.TAB_DOWNLOADED).performClick()
        composeRule.onNodeWithTag(DownloadsTags.STORAGE_LABEL).assertExists()
    }

    /**
     * F7.10 review: a pushed flow, a tab switch, then system back returns to
     * the last visited tab - the popped tab entry is the one the tab
     * navigation pushed underneath the pushed flow.
     */
    @Test
    fun pushedFlowSwitchTabBackReturnsToLastTab() {
        openBookFromSearch()
        composeRule.onNodeWithTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE).assertExists()
        // Switch to Library: the pushed detail is popped above the last tab.
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.TAB_ALL).assertExists()
        // System back: Library was pushed over Search, so back lands on Search.
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.awaitTag(SearchTags.OPEN)
    }

    private fun openBookFromSearch() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextClearance()
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test")
        composeRule.awaitTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(org.readaloud.app.ui.screens.detail.BookDetailTags.TITLE)
        composeRule.waitForIdle()
    }
}