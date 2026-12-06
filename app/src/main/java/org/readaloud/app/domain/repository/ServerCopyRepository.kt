package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.ServerCopy

interface ServerCopyRepository {
    fun observeCopies(): Flow<List<ServerCopy>>
    suspend fun get(bookKey: String): ServerCopy?
    suspend fun upsert(copy: ServerCopy)
    suspend fun delete(bookKey: String)
}