// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery
import org.readaloud.app.data.local.db.entity.OfflineCatalogueEntry

@Dao
interface OfflineCatalogueDao {
    @Upsert
    suspend fun store(entries: List<OfflineCatalogueEntry>)

    @Query("SELECT * FROM offline_catalogue WHERE source = :source AND account = :account AND recordingId = :recordingId")
    suspend fun find(source: String, account: String, recordingId: String): OfflineCatalogueEntry?

    @RawQuery
    suspend fun read(query: SupportSQLiteQuery): List<OfflineCatalogueEntry>

    @Query("""
        DELETE FROM offline_catalogue WHERE source = :source AND account = :account AND recordingId IN (
            SELECT recordingId FROM offline_catalogue WHERE source = :source AND account = :account
            ORDER BY observedAt DESC, recordingId LIMIT -1 OFFSET :limit
        )
    """)
    suspend fun trim(source: String, account: String, limit: Int)
}
