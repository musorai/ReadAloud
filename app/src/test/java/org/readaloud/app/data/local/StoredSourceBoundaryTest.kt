// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local

import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.FollowDao
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.dao.SeriesDao
import org.readaloud.app.data.local.db.dao.UpdateEventDao
import org.readaloud.app.data.local.db.dao.WorkStateDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.data.local.db.entity.FollowEntity
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity
import org.readaloud.app.data.local.db.entity.SeriesBookEntity
import org.readaloud.app.data.local.db.entity.SeriesEntity
import org.readaloud.app.data.local.db.entity.UpdateEventEntity
import org.readaloud.app.data.repository.RoomFollowRepository
import org.readaloud.app.data.repository.RoomPlaybackRepository
import org.readaloud.app.data.repository.RoomSeriesRepository
import org.readaloud.app.data.repository.RoomUpdateRepository
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.allowsExternalLookup
import org.readaloud.app.domain.model.isPrivateSource
import org.readaloud.app.domain.model.normalizedAccountKey

class StoredSourceBoundaryTest {

    @Test
    fun unknownSourceRowsAreSkippedNeverRelabelled() = runBlocking {
        assertNull(BookSource.fromStoredOrNull("FUTURE_SOURCE"))
        assertNull(BookSource.fromStoredOrNull(""))
        assertNull(book("unknown", "FUTURE_SOURCE").toDomainOrNull())
        assertNull(chapter("unknown", "FUTURE_SOURCE").toDomainOrNull())
        assertEquals(
            listOf("known"),
            listOf(book("unknown", "FUTURE_SOURCE"), book("known", "LIBRIVOX"))
                .mapNotNull { it.toDomainOrNull() }.map { it.id },
        )

        val positions = listOf(position("unknown", "FUTURE_SOURCE"), position("known", "LIBRIVOX"))
        val playback = RoomPlaybackRepository(
            dao(PlaybackPositionDao::class.java, "observeAll" to flowOf(positions)),
            dao(BookDao::class.java),
        )
        assertEquals(listOf("known"), playback.observeAllPositions().first().map { it.bookId })

        val follows = listOf(follow("unknown", "FUTURE_SOURCE"), follow("known", "LIBRIVOX"))
        val followRepository = RoomFollowRepository(dao(FollowDao::class.java, "observeAll" to flowOf(follows)))
        assertEquals(listOf("known"), followRepository.observeFollows().first().map { it.externalId })

        val series = listOf(series("unknown", "FUTURE_SOURCE"), series("known", "LIBRIVOX"))
        val memberships = listOf(membership("unknown", "FUTURE_SOURCE"), membership("known", "LIBRIVOX"))
        val seriesRepository = RoomSeriesRepository(
            dao(SeriesDao::class.java, "observeAll" to flowOf(series), "observeBooks" to flowOf(memberships)),
            dao(WorkStateDao::class.java),
        )
        assertEquals(listOf("known"), seriesRepository.observeSeries().first().map { it.externalId })
        assertEquals(listOf("known"), seriesRepository.observeBooks("series").first().map { it.bookId })

        val events = listOf(event("unknown", "FUTURE_SOURCE"), event("known", "LIBRIVOX"))
        val updateRepository = RoomUpdateRepository(dao(UpdateEventDao::class.java, "observeAll" to flowOf(events)))
        assertEquals(listOf("known"), updateRepository.observeEvents().first().map { it.bookId })
    }

    @Test
    fun nineExistingStoredNamesRoundTrip() {
        val expected = listOf(
            "LIBRIVOX", "AKNINGA", "ABS_SERVER", "INTERNET_ARCHIVE", "KNIGAVUHE",
            "YANDEX_BOOKS", "LIBRO_FM", "LITRES", "YOUTUBE",
        )
        assertEquals(expected, BookSource.entries.map { it.name })
        BookSource.entries.forEach { source ->
            assertEquals(source, BookSource.fromStoredOrNull(source.name))
            assertEquals(source, book("book", source.name).toDomainOrNull()?.source)
            assertEquals(source, chapter("chapter", source.name).toDomainOrNull()?.bookSource)
            assertEquals(!source.isPrivateSource(), source.allowsExternalLookup(explicitConsent = false))
            assertTrue(source.allowsExternalLookup(explicitConsent = true))
            if (source == BookSource.ABS_SERVER) {
                assertNull(source.normalizedAccountKey("", "user", "library"))
                assertNull(source.normalizedAccountKey("https://server.example", " ", "library"))
                assertEquals(
                    "22:https://server.example4:user3:lib",
                    source.normalizedAccountKey(" https://server.example/ ", " user ", " lib "),
                )
            } else {
                assertEquals("public", source.normalizedAccountKey("", "", ""))
            }
        }
        assertFalse(BookSource.ABS_SERVER.allowsExternalLookup(explicitConsent = false))
    }

    private fun book(id: String, source: String) = BookEntity(
        id = id, source = source, title = "Title", author = "Author",
        genre = null, description = null, coverUrl = null, durationMs = null,
    )

    private fun chapter(id: String, source: String) = ChapterEntity(
        id = id, bookId = "book", bookSource = source, position = 1,
        title = "Chapter", audioUrl = "https://audio.example/chapter", durationMs = null,
    )

    private fun position(id: String, source: String) = PlaybackPositionEntity(
        bookId = id, bookSource = source, chapterId = "chapter", positionMs = 1L, updatedAt = 1L,
    )

    private fun follow(id: String, source: String) = FollowEntity(
        id = id, type = FollowEntityType.AUTHOR.name, source = source,
        externalId = id, displayName = id, followedAt = 1L,
    )

    private fun series(id: String, source: String) = SeriesEntity(
        id = id, source = source, externalId = id, name = id, updatedAt = 1L,
    )

    private fun membership(id: String, source: String) = SeriesBookEntity(
        seriesId = "series", bookSource = source, bookId = id,
        position = null, orderIndex = 0, addedAt = 1L,
    )

    private fun event(id: String, source: String) = UpdateEventEntity(
        id = id, bookSource = source, bookId = id, title = id, author = null,
        reasonType = FollowEntityType.AUTHOR.name, reasonLabel = id,
        createdAt = 1L, seen = false, dismissed = false,
    )

    private fun <T> dao(type: Class<T>, vararg methods: Pair<String, Any?>): T {
        val values = methods.toMap()
        return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            values[method.name] ?: throw UnsupportedOperationException("Unexpected DAO call: ${method.name}")
        })
    }
}
