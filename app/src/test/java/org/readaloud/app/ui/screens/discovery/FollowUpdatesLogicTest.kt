// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import org.junit.Assert.assertEquals
import org.junit.Test
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateEvent

class FollowUpdatesLogicTest {

    private fun event(
        id: String,
        createdAt: Long,
        dismissed: Boolean = false,
    ) = UpdateEvent(
        id = id,
        bookSource = BookSource.LITRES,
        bookId = id,
        title = "Title $id",
        author = "Author $id",
        reasonType = FollowEntityType.AUTHOR,
        reasonLabel = "Followed author",
        createdAt = createdAt,
        seen = false,
        dismissed = dismissed,
    )

    private fun follow(id: String = "follow-1") = Follow(
        id = id,
        type = FollowEntityType.AUTHOR,
        source = BookSource.LITRES,
        externalId = id,
        displayName = "Author One",
        followedAt = 1L,
    )

    @Test
    fun activeRowsSortByDateThenIdCapAtLimitAndFilterCovers() {
        val state = selectFollowUpdates(
            events = listOf(
                event("b", createdAt = 200L),
                event("old", createdAt = 100L),
                event("a", createdAt = 200L),
                event("new", createdAt = 300L),
                event("latest", createdAt = 400L),
            ),
            follows = emptyList(),
            hasAnyStoredUpdates = true,
            covers = mapOf(
                "LITRES:latest" to "latest.jpg",
                "LITRES:new" to "new.jpg",
                "LITRES:a" to "a.jpg",
                "LITRES:b" to "b.jpg",
                "LITRES:stale" to "stale.jpg",
            ),
        )

        assertEquals(FollowModuleMode.ROWS, state.mode)
        assertEquals(listOf("latest", "new", "a"), state.rows.map { it.id })
        assertEquals(
            mapOf(
                "LITRES:latest" to "latest.jpg",
                "LITRES:new" to "new.jpg",
                "LITRES:a" to "a.jpg",
            ),
            state.covers,
        )
    }

    @Test
    fun noEventsHistoryOrFollowsShowsColdCard() {
        val state = selectFollowUpdates(
            events = emptyList(),
            follows = emptyList(),
            hasAnyStoredUpdates = false,
        )

        assertEquals(FollowModuleMode.COLD_CARD, state.mode)
        assertEquals(emptyList<UpdateEvent>(), state.rows)
    }

    @Test
    fun storedHistoryOrExistingFollowsSuppressColdCard() {
        val dismissedHistory = selectFollowUpdates(
            events = emptyList(),
            follows = emptyList(),
            hasAnyStoredUpdates = true,
        )
        val existingFollow = selectFollowUpdates(
            events = emptyList(),
            follows = listOf(follow()),
            hasAnyStoredUpdates = false,
        )

        assertEquals(FollowModuleMode.HIDDEN, dismissedHistory.mode)
        assertEquals(FollowModuleMode.HIDDEN, existingFollow.mode)
    }

    @Test
    fun dismissedEventsAreFilteredDefensively() {
        val state = selectFollowUpdates(
            events = listOf(
                event("dismissed", createdAt = 300L, dismissed = true),
                event("active", createdAt = 200L),
            ),
            follows = emptyList(),
            hasAnyStoredUpdates = true,
        )

        assertEquals(FollowModuleMode.ROWS, state.mode)
        assertEquals(listOf("active"), state.rows.map { it.id })
    }
}
