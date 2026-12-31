// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import org.readaloud.app.testing.awaitTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.domain.model.DownloadDestination
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.WorkManagerTestRule
import org.readaloud.app.ui.screens.detail.DestinationSheetTags
import org.readaloud.app.ui.screens.search.SearchTags

/**
 * E2E: the per-download destination sheet (Phase 9 Task 9.4): opens for
 * public-source books when configured and unremembered, picking SERVER enqueues
 * a copy, and a remembered destination skips the sheet.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DestinationSheetE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    /**
     * F0.3 isolation: the WorkManager comes from the shared test rule, which
     * tears it down again after every test. The previous on-demand manual
     * initialization here left the instance installed for the whole process,
     * and [org.readaloud.app.testing.WorkManagerTestRuleIsolationTest] then
     * failed whenever it ran after this class.
     */
    @get:Rule(order = 1)
    val workManagerRule = WorkManagerTestRule()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun openFirstBook() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.FIELD)
        composeRule.onNodeWithTag(SearchTags.FIELD).performTextInput("Test Book")
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${SearchTags.RESULT_ROW}.LIBRIVOX.book1").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag("detail.downloadAll")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun sheetOpensForPublicBookWhenUnremembered() {
        FakeHolder.settingsRepository.state.value = AppSettings(absUrl = "http://abs.example:13378")
        openFirstBook()
        composeRule.onNodeWithTag("detail.downloadAll").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag(DestinationSheetTags.OPTION + "." + DownloadDestination.SERVER.name)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun pickingServerEnqueuesCopy() {
        FakeHolder.settingsRepository.state.value = AppSettings(absUrl = "http://abs.example:13378")
        openFirstBook()
        composeRule.onNodeWithTag("detail.downloadAll").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithTag(DestinationSheetTags.OPTION + "." + DownloadDestination.SERVER.name)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(DestinationSheetTags.OPTION + "." + DownloadDestination.SERVER.name).performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.serverCopyRepository.copies.value.any { it.status == CopyStatus.COPYING }
        }
        assertTrue(
            FakeHolder.serverCopyRepository.copies.value.any { it.status == CopyStatus.COPYING },
        )
    }

    @Test
    fun rememberedDestinationSkipsSheet() {
        FakeHolder.settingsRepository.state.value = AppSettings(
            absUrl = "http://abs.example:13378",
            downloadDestination = DownloadDestination.SERVER,
            rememberDownloadDestination = true,
        )
        openFirstBook()
        composeRule.onNodeWithTag("detail.downloadAll").performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            FakeHolder.serverCopyRepository.copies.value.isNotEmpty()
        }
        assertTrue(
            composeRule.onAllNodesWithTag(DestinationSheetTags.SHEET)
                .fetchSemanticsNodes().isEmpty(),
        )
    }
}