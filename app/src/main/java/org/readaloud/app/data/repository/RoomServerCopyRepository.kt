// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.ServerCopyDao
import org.readaloud.app.data.local.db.entity.ServerCopyEntity
import org.readaloud.app.domain.model.CopyStatus
import org.readaloud.app.domain.model.ServerCopy
import org.readaloud.app.domain.repository.ServerCopyRepository

@Singleton
class RoomServerCopyRepository @Inject constructor(
    private val dao: ServerCopyDao,
) : ServerCopyRepository {

    override fun observeCopies(): Flow<List<ServerCopy>> =
        dao.observeAll().map { list -> list.map { it.toDomain() } }

    override suspend fun get(bookKey: String): ServerCopy? = dao.get(bookKey)?.toDomain()

    override suspend fun upsert(copy: ServerCopy) {
        dao.upsert(
            ServerCopyEntity(
                bookKey = copy.bookKey,
                itemId = copy.itemId,
                status = copy.status.name,
                copiedAt = copy.copiedAt,
                bookId = copy.bookId,
                source = copy.source,
                title = copy.title,
                author = copy.author,
            ),
        )
    }

    override suspend fun delete(bookKey: String) = dao.delete(bookKey)

    override suspend fun deleteUnlessMarked(bookKey: String): Boolean =
        dao.deleteUnlessMarked(bookKey) > 0

    override suspend fun markCopyingUnlessSent(copy: ServerCopy): Boolean =
        dao.markCopyingUnlessSent(
            ServerCopyEntity(
                bookKey = copy.bookKey,
                itemId = copy.itemId,
                status = CopyStatus.COPYING.name,
                copiedAt = copy.copiedAt,
                bookId = copy.bookId,
                source = copy.source,
                title = copy.title,
                author = copy.author,
            ),
        )

    override suspend fun upsertFailureUnlessMarked(copy: ServerCopy) {
        dao.upsertFailureUnlessMarked(
            ServerCopyEntity(
                bookKey = copy.bookKey,
                itemId = copy.itemId,
                status = copy.status.name,
                copiedAt = copy.copiedAt,
                bookId = copy.bookId,
                source = copy.source,
                title = copy.title,
                author = copy.author,
            ),
        )
    }

    private fun ServerCopyEntity.toDomain() = ServerCopy(
        bookKey = bookKey,
        itemId = itemId,
        status = try {
            CopyStatus.valueOf(status)
        } catch (_: IllegalArgumentException) {
            CopyStatus.FAILED
        },
        copiedAt = copiedAt,
        bookId = bookId,
        source = source,
        title = title,
        author = author,
    )
}