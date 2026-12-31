// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.ActiveLibraryImportItem
import org.readaloud.app.data.local.db.entity.LibraryImportBatch
import org.readaloud.app.data.local.db.entity.LibraryImportItem
import org.readaloud.app.data.local.db.entity.LibraryBookEdit
import org.readaloud.app.data.local.db.entity.PersonalLibraryItem

private const val ACTIVE_IMPORTS = """
SELECT item.batchId, batch.source, item.library, item.identity, item.payload
FROM library_import_items AS item
JOIN library_import_batches AS batch ON batch.id = item.batchId
WHERE batch.undone = 0 AND item.deleted = 0 AND NOT EXISTS (
    SELECT 1 FROM library_import_items AS newer
    JOIN library_import_batches AS newerBatch ON newerBatch.id = newer.batchId
    WHERE newerBatch.undone = 0 AND newerBatch.source = batch.source
        AND newer.library = item.library AND newer.identity = item.identity
        AND newer.batchId > item.batchId
)
"""

@Dao
interface LibraryImportDao {
    @Insert
    suspend fun insertBatch(batch: LibraryImportBatch): Long

    @Insert
    suspend fun insertItems(items: List<LibraryImportItem>)

    @Query(ACTIVE_IMPORTS)
    suspend fun activeItems(): List<ActiveLibraryImportItem>

    @Query("""
        SELECT active.source, active.library, active.identity, active.payload,
            edits.completion, edits.rating, COALESCE(edits.hasRatingOverride, 0) AS hasRatingOverride, edits.linkedRecording
        FROM ($ACTIVE_IMPORTS) AS active
        LEFT JOIN library_book_edits AS edits
          ON edits.source = active.source AND edits.library = active.library AND edits.identity = active.identity
    """)
    fun observeCollection(): Flow<List<PersonalLibraryItem>>

    @Query("SELECT * FROM library_book_edits WHERE source = :source AND library = :library AND identity = :identity")
    suspend fun getEdit(source: String, library: String, identity: String): LibraryBookEdit?

    @Query("SELECT * FROM library_book_edits")
    suspend fun allEdits(): List<LibraryBookEdit>

    @Upsert
    suspend fun saveEdit(edit: LibraryBookEdit)

    @Query("DELETE FROM library_book_edits WHERE source = :source AND library = :library AND identity = :identity")
    suspend fun deleteEdit(source: String, library: String, identity: String)

    @Query("SELECT * FROM library_import_batches WHERE undone = 0 ORDER BY id DESC LIMIT 1")
    fun observeLatestBatch(): Flow<LibraryImportBatch?>

    @Query("UPDATE library_import_batches SET undone = 1 WHERE id = :id AND undone = 0")
    suspend fun undo(id: Long): Int
}
