// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType

/**
 * Phase 12: RoomFollowRepository against in-memory Room, covering the follow
 * contract from the product doc (section 4.3): idempotent re-follow,
 * provider-scoped identity, and per-type observation.
 */
@RunWith(AndroidJUnit4::class)
class FollowRepositoryTest {

    private lateinit var database: ReadAloudDatabase
    private lateinit var repository: RoomFollowRepository

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadAloudDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = RoomFollowRepository(database.followDao())
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun followThenObserve() = runTest {
        repository.follow(FollowEntityType.AUTHOR, BookSource.LIBRIVOX, "author-1", "Jane Doe")
        val follows = repository.observeFollows().first { it.isNotEmpty() }
        assertEquals(1, follows.size)
        assertEquals("Jane Doe", follows[0].displayName)
        assertEquals(BookSource.LIBRIVOX, follows[0].source)
    }

    @Test
    fun refollowIsIdempotent() = runTest {
        repository.follow(FollowEntityType.AUTHOR, BookSource.LIBRIVOX, "author-1", "Jane Doe")
        repository.follow(FollowEntityType.AUTHOR, BookSource.LIBRIVOX, "author-1", "Jane Doe")
        val follows = repository.observeFollows().first { it.isNotEmpty() }
        assertEquals(1, follows.size)
    }

    @Test
    fun sameExternalIdDifferentSourceIsADifferentFollow() = runTest {
        repository.follow(FollowEntityType.NARRATOR, BookSource.LIBRIVOX, "same-id", "Reader")
        repository.follow(FollowEntityType.NARRATOR, BookSource.INTERNET_ARCHIVE, "same-id", "Reader")
        val follows = repository.observeFollows().first { it.size == 2 }
        assertEquals(2, follows.size)
    }

    @Test
    fun sameExternalIdDifferentTypeIsADifferentFollow() = runTest {
        repository.follow(FollowEntityType.AUTHOR, BookSource.LIBRIVOX, "same-id", "Name")
        repository.follow(FollowEntityType.NARRATOR, BookSource.LIBRIVOX, "same-id", "Name")
        val follows = repository.observeFollows().first { it.size == 2 }
        assertEquals(2, follows.size)
    }

    @Test
    fun unfollowDeletesOnlyTheMatchingIdentity() = runTest {
        repository.follow(FollowEntityType.GENRE, BookSource.LIBRIVOX, "fantasy", "Fantasy")
        repository.follow(FollowEntityType.GENRE, BookSource.LIBRIVOX, "scifi", "Sci-Fi")
        repository.unfollow(FollowEntityType.GENRE, BookSource.LIBRIVOX, "fantasy")
        val follows = repository.observeFollows().first { it.isEmpty() || it.size == 1 }
        assertEquals(1, follows.size)
        assertEquals("scifi", follows[0].externalId)
        assertFalse(repository.isFollowing(FollowEntityType.GENRE, BookSource.LIBRIVOX, "fantasy"))
        assertTrue(repository.isFollowing(FollowEntityType.GENRE, BookSource.LIBRIVOX, "scifi"))
    }

    @Test
    fun observeByTypeFilters() = runTest {
        repository.follow(FollowEntityType.AUTHOR, BookSource.LIBRIVOX, "a1", "Author One")
        repository.follow(FollowEntityType.SERIES, BookSource.INTERNET_ARCHIVE, "s1", "Series One")
        val authors = repository.observeFollows(FollowEntityType.AUTHOR).first { it.isNotEmpty() }
        assertEquals(1, authors.size)
        assertEquals("Author One", authors[0].displayName)
    }
}