// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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
    fun homePopularLaneOpensFullFeedList() {
        val b = org.readaloud.app.domain.model.Book(
            id = "slPop", source = org.readaloud.app.domain.model.BookSource.LITRES,
            title = "Popular Shelf Book", author = "Shelf Author",
        )
        org.readaloud.app.testing.FakeHolder.bookRepository.detailsToReturn =
            org.readaloud.app.domain.model.BookDetails(book = b, chapters = emptyList())
        org.readaloud.app.testing.FakeHolder.bookRepository.popularFreeFeedPages = mapOf(
            0 to org.readaloud.app.domain.model.SourcePage(books = listOf(b), fullPage = false),
        )
        org.readaloud.app.testing.FakeHolder.settingsRepository.state.value =
            org.readaloud.app.testing.FakeHolder.settingsRepository.state.value.copy(
                enabledSources = listOf(org.readaloud.app.domain.model.BookSource.LITRES.name),
                discoverySourceMode = org.readaloud.app.domain.model.DiscoverySourceMode.EXPLICIT,
            )
        composeRule.scrollToHomeShelf("POPULAR:LITRES:FEED_POPULARITY")
        composeRule.awaitTag("${org.readaloud.app.ui.screens.home.HomeTags.SEE_ALL}.POPULAR")
        composeRule.onNodeWithTag("${org.readaloud.app.ui.screens.home.HomeTags.SEE_ALL}.POPULAR").performClick()
        val rowTag = "${org.readaloud.app.ui.screens.shelflist.ShelfListTags.ROW}.LITRES.slPop"
        composeRule.awaitTag(rowTag)
        composeRule.onNodeWithTag(rowTag).performClick()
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