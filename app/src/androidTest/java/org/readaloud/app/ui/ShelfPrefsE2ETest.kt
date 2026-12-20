package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.SemanticsProperties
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
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.PlaybackPosition
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.fakeBooks
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.settings.SettingsTags

/**
 * E2E: shelf show/hide/reorder preferences (plan Task 11.x). Hiding removes
 * the Home lane but never the data; restore returns to the defaults; reordering
 * changes the lane sequence. Preferences persist in settings.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class ShelfPrefsE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    private fun seedContinueLane() {
        val book = fakeBooks[0]
        FakeHolder.playbackRepository.continueItems.value = listOf(
            ContinueItem(
                book = book,
                position = PlaybackPosition(
                    book.id, book.source, "${book.id}-ch1", 30_000, System.currentTimeMillis(),
                ),
                chapterIndex = 0,
                chapterCount = 1,
                progressFraction = 0.3f,
                isFinished = false,
            ),
        )
    }

    private fun goToSettings() {
        composeRule.onNodeWithTag("nav.settings").performClick()
        composeRule.onNodeWithTag(SettingsTags.VERSION).assertExists()
    }

    private fun backToHome() {
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag("home.shelves")
    }

    // Shelves may not fit on the same screen. Query the actual lazy list
    // order rather than using the clipped bounds of offscreen cards.
    private fun assertBefore(first: String, second: String) {
        composeRule.waitUntil(timeoutMillis = 5000) {
            val index = composeRule.onNodeWithTag("home.shelves").fetchSemanticsNode()
                .config[SemanticsProperties.IndexForKey]
            index(first) >= 0 && index(first) < index(second)
        }
    }

    @Test
    fun hideRemovesTheLaneAndRestoreBringsItBack() {
        seedContinueLane()
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")

        goToSettings()
        composeRule.onNodeWithTag("${SettingsTags.SHELF_TOGGLE}.CONTINUE_LISTENING").performScrollTo()
        composeRule.onNodeWithTag("${SettingsTags.SHELF_TOGGLE}.CONTINUE_LISTENING").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.hiddenShelves.contains("CONTINUE_LISTENING")
        }
        backToHome()
        // The lane is gone from Home; the continue data is untouched.
        composeRule.waitUntil(timeoutMillis = 5000) {
            composeRule.onAllNodesWithTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")
                .fetchSemanticsNodes().isEmpty()
        }
        assertTrue(FakeHolder.playbackRepository.continueItems.value.size == 1)

        goToSettings()
        composeRule.onNodeWithTag(SettingsTags.SHELF_RESTORE).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.SHELF_RESTORE).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.hiddenShelves.isEmpty()
        }
        backToHome()
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")
    }

    @Test
    fun reorderChangesTheLaneSequence() {
        seedContinueLane()
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.CONTINUE_LISTENING")
        // Default order (discovery design 1): Continue Listening first; the
        // For you / Popular lanes sit between it and Recently Available.
        assertBefore("CONTINUE_LISTENING", "RECENTLY_AVAILABLE")

        goToSettings()
        composeRule.onNodeWithTag("${SettingsTags.SHELF_UP}.RECENTLY_AVAILABLE").performScrollTo()
        // Moves up one slot per click. From the discovery default order
        // [CL, REC, POPULAR, CS, RA, SS, EG] THREE moves put Recently
        // Available directly below Continue Listening.
        composeRule.onNodeWithTag("${SettingsTags.SHELF_UP}.RECENTLY_AVAILABLE").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.shelfOrder.getOrNull(3) == "RECENTLY_AVAILABLE"
        }
        composeRule.onNodeWithTag("${SettingsTags.SHELF_UP}.RECENTLY_AVAILABLE").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.shelfOrder.getOrNull(2) == "RECENTLY_AVAILABLE"
        }
        composeRule.onNodeWithTag("${SettingsTags.SHELF_UP}.RECENTLY_AVAILABLE").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.shelfOrder.firstOrNull() == "CONTINUE_LISTENING" &&
                FakeHolder.settingsRepository.state.value.shelfOrder.getOrNull(1) == "RECENTLY_AVAILABLE"
        }
        // A fourth move puts Recently Available ABOVE Continue Listening.
        composeRule.onNodeWithTag("${SettingsTags.SHELF_UP}.RECENTLY_AVAILABLE").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.shelfOrder.firstOrNull() == "RECENTLY_AVAILABLE"
        }
        backToHome()
        assertBefore("RECENTLY_AVAILABLE", "CONTINUE_LISTENING")

        // Restore defaults returns to the shipped order.
        goToSettings()
        composeRule.onNodeWithTag(SettingsTags.SHELF_RESTORE).performScrollTo()
        composeRule.onNodeWithTag(SettingsTags.SHELF_RESTORE).performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            FakeHolder.settingsRepository.state.value.shelfOrder.isEmpty()
        }
        backToHome()
        assertBefore("CONTINUE_LISTENING", "RECENTLY_AVAILABLE")
    }
}