// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.dao.SavedSearchDao
import org.readaloud.app.data.local.db.entity.SavedSearchEntity
import org.readaloud.app.domain.model.SavedSearch
import org.readaloud.app.domain.model.SavedSearchQuery
import org.readaloud.app.domain.repository.SavedSearchRepository

@Singleton
class RoomSavedSearchRepository @Inject constructor(
    private val dao: SavedSearchDao,
    private val json: Json,
) : SavedSearchRepository {

    override fun observeSavedSearches(): Flow<List<SavedSearch>> =
        dao.observeAll().map { list -> list.mapNotNull { it.toDomain() } }

    override fun observePinned(): Flow<List<SavedSearch>> =
        dao.observePinned().map { list -> list.mapNotNull { it.toDomain() } }

    override suspend fun get(id: String): SavedSearch? = dao.getById(id)?.toDomain()

    override suspend fun save(name: String, query: SavedSearchQuery): SavedSearch {
        val saved = SavedSearch(
            id = UUID.randomUUID().toString(),
            name = name,
            query = query,
            pinnedToHome = false,
            createdAt = System.currentTimeMillis(),
        )
        dao.upsert(saved.toEntity())
        return saved
    }

    override suspend fun update(saved: SavedSearch) {
        dao.upsert(saved.toEntity())
    }

    override suspend fun delete(id: String) = dao.deleteById(id)

    override suspend fun setPinned(id: String, pinned: Boolean) = dao.setPinned(id, pinned)

    private fun SavedSearchEntity.toDomain(): SavedSearch? {
        // A corrupted/unknown query JSON is skipped rather than crashing the list;
        // the search simply disappears until re-saved. kotlinx.serialization
        // throws SerializationException, an IllegalArgumentException.
        val query = try {
            json.decodeFromString<SavedSearchQuery>(queryJson)
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        return SavedSearch(id = id, name = name, query = query, pinnedToHome = pinnedToHome, createdAt = createdAt)
    }

    private fun SavedSearch.toEntity() = SavedSearchEntity(
        id = id,
        name = name,
        queryJson = json.encodeToString(SavedSearchQuery.serializer(), query),
        pinnedToHome = pinnedToHome,
        createdAt = createdAt,
    )
}