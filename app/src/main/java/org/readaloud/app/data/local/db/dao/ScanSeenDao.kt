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
     * into immortality by repeated rescans.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(rows: List<ScanSeenEntity>)

    /** Age-based pruning only (D8): the window content never drives deletes. */
    @Query("DELETE FROM scan_seen WHERE first_seen_at < :cutoff")
    suspend fun pruneOlderThan(cutoff: Long)
}
