// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.updates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.prefs.baselineKey
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.domain.model.SourcePriority
import org.readaloud.app.ui.screens.detail.followedKindsFor

class Phase0FollowIdentityTest {

    @Test
    fun sameDisplayNameDoesNotFollowDifferentExternalId() {
        val book = Book(
            id = "book-1",
            source = BookSource.ABS_SERVER,
            title = "A book",
            author = "Shared Name",
        )
        val differentIdentity = Follow(
            id = "follow-1",
            type = FollowEntityType.AUTHOR,
            source = BookSource.ABS_SERVER,
            externalId = "author-42",
            displayName = "Shared Name",
            followedAt = 1L,
        )

        assertFalse(
            matchesFollowIdentity(
                differentIdentity,
                BookSource.ABS_SERVER,
                FollowEntityType.AUTHOR,
                book.author,
            ),
        )
        assertEquals(emptySet<String>(), followedKindsFor(book, listOf(differentIdentity)))

        val nameKeyedIdentity = differentIdentity.copy(externalId = book.author)
        assertTrue(
            matchesFollowIdentity(
                nameKeyedIdentity,
                BookSource.ABS_SERVER,
                FollowEntityType.AUTHOR,
                book.author,
            ),
        )
        assertEquals(setOf("AUTHOR"), followedKindsFor(book, listOf(nameKeyedIdentity)))
    }

    @Test
    fun missingPriorityClampsAndDisconnectedAccountDoesNotFanOut() {
        val priority = SourcePriority(
            providers = mapOf(ListeningCategory.FREE to listOf(BookSource.LIBRIVOX)),
        )
        assertEquals(0, priority.providersIn(ListeningCategory.FREE).indexOf(BookSource.LIBRIVOX))
        assertEquals(
            Int.MAX_VALUE,
            priority.providersIn(ListeningCategory.FREE).indexOf(BookSource.INTERNET_ARCHIVE),
        )
        assertEquals(
            listOf(BookSource.LIBRIVOX),
            priority.move(ListeningCategory.FREE, BookSource.INTERNET_ARCHIVE, 1)
                .providersIn(ListeningCategory.FREE),
        )

        val disconnected = AppSettings(
            enabledSources = listOf(BookSource.ABS_SERVER.name),
            absUrl = "https://abs.example",
            absUsername = " ",
        )
        assertFalse(BookSource.ABS_SERVER in DiscoveryScope.enabledSources(disconnected))
        assertNull(baselineKey(BookSource.ABS_SERVER, disconnected))

        val connected = disconnected.copy(absUsername = "reader")
        assertTrue(BookSource.ABS_SERVER in DiscoveryScope.enabledSources(connected))
        val accountBaseline = baselineKey(BookSource.ABS_SERVER, connected)
        assertNotNull(accountBaseline)
        assertNotEquals(baselineKey(BookSource.ABS_SERVER), accountBaseline)
        assertEquals(9, BookSource.entries.size)
    }
}
