// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.testing.FakeBookDao

class RoomFollowCoverSourceTest {

    private fun event(id: String) = UpdateEvent(
        id = "event-$id",
        bookSource = BookSource.LITRES,
        bookId = id,
        title = "Title $id",
        author = "Author One",
        reasonType = FollowEntityType.AUTHOR,
        reasonLabel = "Followed author",
        createdAt = 1_700_000_000_000L,
        seen = false,
        dismissed = false,
    )

    private fun entity(id: String, coverUrl: String?) = BookEntity(
        id = id,
        source = BookSource.LITRES.name,
        title = "Title $id",
        author = "Author One",
        genre = null,
        description = null,
        coverUrl = coverUrl,
        durationMs = null,
        workKey = null,
    )

    @Test
    fun unkeyedBookCoverIsReturnedAndMissingBooksAreOmitted() = runTest {
        val dao = FakeBookDao()
        dao.insertOrIgnore(entity("b1", "https://covers.example/c1.jpg"))

        assertTrue(dao.getByIds(listOf("b1"), BookSource.LITRES.name).isEmpty())

        val covers = RoomFollowCoverSource(dao).coverUrlsFor(listOf(event("b1"), event("missing")))

        assertEquals(mapOf("LITRES:b1" to "https://covers.example/c1.jpg"), covers)
    }

    @Test
    fun emptyEventsDoNotQueryTheDao() = runTest {
        val delegate = FakeBookDao()
        var queries = 0
        val dao = object : BookDao by delegate {
            override suspend fun getByIds(
                ids: List<String>,
                source: String,
                includeUnkeyed: Boolean,
            ): List<BookEntity> {
                queries++
                return delegate.getByIds(ids, source, includeUnkeyed)
            }
        }

        val covers = RoomFollowCoverSource(dao).coverUrlsFor(emptyList())

        assertTrue(covers.isEmpty())
        assertEquals(0, queries)
    }
}
