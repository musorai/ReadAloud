package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import org.readaloud.app.ui.screens.downloads.DownloadsTags
import org.readaloud.app.ui.screens.library.LibraryTags
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.settings.SettingsTags

/**
 * E2E: bottom navigation and settings route (plan Phase 7, navigation rows).
 * Runs against in-memory fakes - no network.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class NavigationE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    @Test
    fun startsOnSearchScreen() {
        composeRule.onNodeWithTag(SearchTags.FIELD).assertExists()
    }

    @Test
    fun bottomNavSwitchesToLibrary() {
        composeRule.onNodeWithTag("nav.library").performClick()
        composeRule.onNodeWithTag(LibraryTags.TAB_ALL).assertExists()
        composeRule.onNodeWithTag(SearchTags.FIELD).assertDoesNotExist()
    }

    @Test
    fun bottomNavSwitchesToDownloads() {
        composeRule.onNodeWithTag("nav.downloads").performClick()
        composeRule.onNodeWithTag(DownloadsTags.EMPTY).assertExists()
    }

    @Test
    fun settingsOpensFromSearchAndShowsVersion() {
        composeRule.onNodeWithTag("nav.settings").performClick()
        composeRule.onNodeWithTag(SettingsTags.VERSION).assertExists()
    }

    @Test
    fun settingsHiddenOnSettingsScreen() {
        composeRule.onNodeWithTag("nav.settings").performClick()
        composeRule.onNodeWithTag("nav.settings").assertDoesNotExist()
    }
}