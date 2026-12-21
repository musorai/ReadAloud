package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.testing.hasHomeShelf
import org.readaloud.app.testing.scrollToHomeShelf
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.shelflist.ShelfListTags

/**
 * The unfiltered New releases feed is available from Discover without a Home pin.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class ShelfListE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        FakeHolder.reset()
    }

    @Test
    fun discoverOpensTheFullFeedList() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag("discover.releases")
        composeRule.onNodeWithTag("discover.releases").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${ShelfListTags.ROW}.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${ShelfListTags.ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
    }

    @Test
    fun lanesWithoutPaginationDoNotOfferSeeAll() {
        // No history means no Continue Listening lane or See all link for it.
        composeRule.scrollToHomeShelf("DISCOVERY_PROFILE:default-balanced")
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.DISCOVERY_PROFILE.default-balanced")
        check(!composeRule.hasHomeShelf("CONTINUE_LISTENING"))
        composeRule.onNodeWithTag("${HomeTags.SEE_ALL}.CONTINUE_LISTENING").assertDoesNotExist()
    }
}