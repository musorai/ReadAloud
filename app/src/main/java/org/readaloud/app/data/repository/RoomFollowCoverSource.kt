// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.domain.repository.FollowCoverSource

@Singleton
class RoomFollowCoverSource @Inject constructor(
    private val bookDao: BookDao,
) : FollowCoverSource {

    override suspend fun coverUrlsFor(events: List<UpdateEvent>): Map<String, String?> {
        if (events.isEmpty()) return emptyMap()
        val covers = mutableMapOf<String, String?>()
        events.groupBy { it.bookSource.name }.forEach { (sourceName, sourceEvents) ->
            val books = bookDao.getByIds(
                ids = sourceEvents.map { it.bookId }.distinct(),
                source = sourceName,
                includeUnkeyed = true,
            ).associateBy { it.id }
            sourceEvents.forEach { event ->
                books[event.bookId]?.coverUrl?.let { coverUrl ->
                    covers["${event.bookSource.name}:${event.bookId}"] = coverUrl
                }
            }
        }
        return covers
    }
}
