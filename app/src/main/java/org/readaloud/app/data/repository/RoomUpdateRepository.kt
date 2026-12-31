// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.UpdateEventDao
import org.readaloud.app.data.local.db.entity.UpdateEventEntity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.model.UpdateEvent
import org.readaloud.app.domain.repository.UpdateRepository

/**
 * Phase 15: Room-backed updates feed. Stored enums are parsed leniently (an
 * unknown reason kind or source is skipped, never crashed on), matching the
 * follow/saved-search repositories.
 */
@Singleton
class RoomUpdateRepository @Inject constructor(
    private val dao: UpdateEventDao,
) : UpdateRepository {

    override fun observeEvents(): Flow<List<UpdateEvent>> =
        dao.observeAll().map { list -> list.mapNotNull { it.toDomain() } }

    override fun observeUnseenCount(): Flow<Int> = dao.observeUnseenCount()

    override suspend fun get(id: String): UpdateEvent? = dao.get(id)?.toDomain()

    override suspend fun recordIfAbsent(event: UpdateEvent): Boolean {
        val inserted = dao.insertIfAbsent(event.toEntity())
        return inserted > 0L
    }

    override suspend fun markSeen(id: String) = dao.markSeen(id)

    override suspend fun markAllSeen() = dao.markAllSeen()

    override suspend fun dismiss(id: String) = dao.dismiss(id)

    private fun UpdateEventEntity.toDomain(): UpdateEvent? {
        val source = BookSource.fromStoredOrNull(bookSource) ?: return null
        val reason = FollowEntityType.fromStored(reasonType) ?: return null
        return UpdateEvent(
            id = id,
            bookSource = source,
            bookId = bookId,
            title = title,
            author = author,
            reasonType = reason,
            reasonLabel = reasonLabel,
            createdAt = createdAt,
            seen = seen,
            dismissed = dismissed,
        )
    }

    private fun UpdateEvent.toEntity() = UpdateEventEntity(
        id = id,
        bookSource = bookSource.name,
        bookId = bookId,
        title = title,
        author = author,
        reasonType = reasonType.name,
        reasonLabel = reasonLabel,
        createdAt = createdAt,
        seen = seen,
        dismissed = dismissed,
    )
}