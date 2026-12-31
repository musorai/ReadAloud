// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.readaloud.app.data.local.db.entity.ScanSeenEntity

@Dao
interface ScanSeenDao {

    @Query("SELECT * FROM scan_seen WHERE source = :source")
    suspend fun allFor(source: String): List<ScanSeenEntity>

    /**
     * Records the scan window (F8.4): existing rows keep their original
     * `first_seen_at`, so a book that stays on the first page is never aged
     * into immortality by repeated rescans. Pair with [touch], which
     * refreshes `last_seen_at` for the ids a complete scan just saw.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(rows: List<ScanSeenEntity>)

    /**
     * Refreshes `last_seen_at` for the page's ids (the targeted update of the
     * preservation pattern): the pruning key follows the book's CURRENT
     * presence on the page, not its first sighting (F8.4 review round).
     */
    @Query(
        "UPDATE scan_seen SET last_seen_at = :seenAt " +
            "WHERE source = :source AND book_id IN (:bookIds)",
    )
    suspend fun touch(source: String, bookIds: List<String>, seenAt: Long)

    /** Age-based pruning only (D8), by the book's last sighting. */
    @Query("DELETE FROM scan_seen WHERE last_seen_at < :cutoff")
    suspend fun pruneOlderThan(cutoff: Long)
}
