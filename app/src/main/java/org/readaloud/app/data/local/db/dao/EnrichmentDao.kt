// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.EnrichmentEntity

@Dao
interface EnrichmentDao {

    @Query("SELECT * FROM enrichment WHERE book_key = :bookKey LIMIT 1")
    fun observe(bookKey: String): Flow<EnrichmentEntity?>

    @Query("SELECT * FROM enrichment WHERE book_key = :bookKey LIMIT 1")
    suspend fun get(bookKey: String): EnrichmentEntity?

    @Upsert
    suspend fun upsert(record: EnrichmentEntity)
}