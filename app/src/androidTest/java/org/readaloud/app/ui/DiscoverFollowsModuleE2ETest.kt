// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.MainActivity
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.domain.repository.FollowCoverSource
import org.readaloud.app.testing.FakeHolder
import org.readaloud.app.testing.awaitTag
import org.readaloud.app.ui.screens.detail.BookDetailTags
import org.readaloud.app.ui.screens.discovery.DiscoverV2Tags
import org.readaloud.app.ui.screens.following.FollowingTags
import org.readaloud.app.ui.screens.search.SearchTags
import org.readaloud.app.ui.screens.updates.UpdatesTags

@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
@MediumTest
class DiscoverFollowsModuleE2ETest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var bookDao: BookDao

    @Inject
    lateinit var followCoverSource: FollowCoverSource

    @Before
    fun setup() {
        hiltRule.inject()
        FakeHolder.reset()
    }

    private fun event(
        id: String,
        title: String = "Book $id",
        author: String? = "Author A",
        reasonLabel: String = "Followed author",
        createdAt: Long = 1_700_000_100_000L,
        dismissed: Boolean = false,
        seen: Boolean = false,
    ) = UpdateEvent(
        id = id,
        bookSource = BookSource.LIBRIVOX,
        bookId = id.substringAfterLast(':').ifBlank { id },
        title = title,
        author = author,
        reasonType = FollowEntityType.AUTHOR,
        reasonLabel = reasonLabel,
        createdAt = createdAt,
        seen = seen,
        dismissed = dismissed,
    )

    private fun openDiscover() {
        composeRule.onNodeWithTag("nav.search").performClick()
        composeRule.awaitTag(SearchTags.LANDING)
    }

    private fun scrollLandingTo(tag: String) {
        composeRule.waitUntil(timeoutMillis = 8_000) {
            runCatching {
                composeRule.onNodeWithTag(DiscoverV2Tags.LIST)
                    .performScrollToNode(hasTestTag(tag))
            }.isSuccess
        }
        composeRule.waitForIdle()
    }

    @Test
    fun followsRowsRenderAllFieldsAndSeeAllOpensUpdates() {
        val first = event(
            id = "LIBRIVOX:u1",
            title = "Followed Book One",
            author = "Leo Tolstoy",
            reasonLabel = "Followed author",
            createdAt = 1_700_000_100_000L,
        )
        val second = event(
            id = "LIBRIVOX:u2",
            title = "Followed Book Two",
            author = "Author Two",
            reasonLabel = "New series",
            createdAt = 1_700_000_200_000L,
        )
        val coverUrl = "https://covers.example/u1.jpg"
        runBlocking {
            bookDao.insertOrIgnore(
                BookEntity(
                    id = "u1",
                    source = BookSource.LIBRIVOX.name,
                    title = first.title,
                    author = "Leo Tolstoy",
                    genre = null,
                    description = null,
                    coverUrl = coverUrl,
                    durationMs = null,
                    workKey = null,
                ),
            )
            assertEquals(coverUrl, followCoverSource.coverUrlsFor(listOf(first))["LIBRIVOX:u1"])
        }
        FakeHolder.updateRepository.events.value = listOf(first, second)

        openDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_FOLLOWS)

        composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_FOLLOWS).assertIsDisplayed()
        composeRule.onNodeWithTag(DiscoverV2Tags.followRowTag(first.id)).assertIsDisplayed()
        composeRule.onNodeWithTag(DiscoverV2Tags.followRowTag(second.id)).assertIsDisplayed()
        composeRule.onNodeWithText("Leo Tolstoy").assertIsDisplayed()
        composeRule.onNodeWithText("Followed author").assertIsDisplayed()
        val expectedDate = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault())
            .format(Date(first.createdAt))
        composeRule.onAllNodesWithText(expectedDate, substring = false).assertCountEquals(2)

        composeRule.onNodeWithTag(DiscoverV2Tags.SEE_ALL_FOLLOWS).performClick()
        composeRule.awaitTag(UpdatesTags.MARK_ALL)
        composeRule.awaitTag("${UpdatesTags.ROW}.${first.id}")
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(SearchTags.LANDING)
    }

    @Test
    fun coldStartFollowCardOpensFollowingViaRealButton() {
        FakeHolder.updateRepository.events.value = emptyList()
        FakeHolder.followRepository.follows.value = emptyList()

        openDiscover()
        scrollLandingTo(DiscoverV2Tags.FOLLOW_COLD_CARD)

        composeRule.onNodeWithTag(DiscoverV2Tags.MODULE_FOLLOWS).assertIsDisplayed()
        composeRule.onNodeWithTag(DiscoverV2Tags.FOLLOW_COLD_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(DiscoverV2Tags.FOLLOW_OPEN).performClick()
        composeRule.awaitTag(FollowingTags.EMPTY)
        composeRule.onNodeWithTag("nav.back").performClick()
        composeRule.awaitTag(SearchTags.LANDING)
    }

    @Test
    fun dismissingLastFollowUpdateNeverShowsColdPrompt() {
        val first = event("LIBRIVOX:u1")
        FakeHolder.updateRepository.events.value = listOf(first)

        openDiscover()
        scrollLandingTo(DiscoverV2Tags.MODULE_FOLLOWS)
        composeRule.onNodeWithTag(DiscoverV2Tags.followRowTag(first.id)).assertIsDisplayed()

        runBlocking { FakeHolder.updateRepository.dismiss(first.id) }
        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodesWithTag(DiscoverV2Tags.MODULE_FOLLOWS)
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onAllNodesWithTag(DiscoverV2Tags.FOLLOW_COLD_CARD).assertCountEquals(0)
        composeRule.onAllNodesWithTag(DiscoverV2Tags.MODULE_FOLLOWS).assertCountEquals(0)
    }

    @Test
    fun followRowTapOpensBookDetailEvenWithoutRoomCache() {
        val book = Book(
            id = "book-remote-1",
            source = BookSource.LIBRIVOX,
            title = "Remote Follow Book",
            author = "Remote Author",
        )
        FakeHolder.bookRepository.books.add(book)
        val first = event(
            id = "LIBRIVOX:book-remote-1",
            title = book.title,
            author = book.author,
        )
        FakeHolder.updateRepository.events.value = listOf(first)
        assertNull(runBlocking { bookDao.getById(book.id, book.source.name) })

        openDiscover()
        scrollLandingTo(DiscoverV2Tags.followRowTag(first.id))
        composeRule.onNodeWithTag(DiscoverV2Tags.followRowTag(first.id)).performClick()

        composeRule.awaitTag(BookDetailTags.TITLE)
        assertTrue("LIBRIVOX:book-remote-1" in FakeHolder.bookRepository.detailsCalls)
    }
}
