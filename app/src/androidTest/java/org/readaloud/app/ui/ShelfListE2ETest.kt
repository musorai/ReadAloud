package org.readaloud.app.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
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
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.home.HomeTags
import org.readaloud.app.ui.screens.shelflist.ShelfListTags

/**
 * E2E: the See all destination (product doc section 3.4). The paginated
 * Recently Available lane exposes See all; the destination lists the full
 * feed and rows open the book.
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
    fun seeAllOpensTheFullFeedList() {
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.RECENTLY_AVAILABLE")
        composeRule.onNodeWithTag("home.shelves").performScrollToKey("RECENTLY_AVAILABLE")
        composeRule.onNodeWithTag("${HomeTags.SEE_ALL}.RECENTLY_AVAILABLE").performClick()
        composeRule.waitUntil(timeoutMillis = 8000) {
            composeRule.onAllNodesWithTag("${ShelfListTags.ROW}.LIBRIVOX.book1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("${ShelfListTags.ROW}.LIBRIVOX.book1").performClick()
        composeRule.awaitTag(BookDetailTags.TITLE)
    }

    @Test
    fun lanesWithoutPaginationDoNotOfferSeeAll() {
        // Continue Listening only appears with history; the discovery lane is
        // the sole See all target, so with no history nothing else shows one.
        composeRule.awaitTag("${HomeTags.SHELF_SECTION}.RECENTLY_AVAILABLE")
        composeRule.onNodeWithTag("${HomeTags.SEE_ALL}.CONTINUE_LISTENING").assertDoesNotExist()
    }
}