// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import org.readaloud.app.data.local.db.entity.PortableRestoreJournal

@Dao
interface PortableRestoreDao {
    @Upsert
    suspend fun save(entry: PortableRestoreJournal)

    @Query("SELECT * FROM portable_restore_journal WHERE id = 0")
    suspend fun pending(): PortableRestoreJournal?

    @Query("DELETE FROM portable_restore_journal WHERE id = 0")
    suspend fun clear()
}
