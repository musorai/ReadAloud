package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.ServerCopyEntity

@Dao
interface ServerCopyDao {
    @Query("SELECT * FROM server_copies ORDER BY copied_at DESC")
    fun observeAll(): Flow<List<ServerCopyEntity>>

    @Query("SELECT * FROM server_copies WHERE book_key = :bookKey")
    suspend fun get(bookKey: String): ServerCopyEntity?

    @Upsert
    suspend fun upsert(copy: ServerCopyEntity)

    @Query("DELETE FROM server_copies WHERE book_key = :bookKey")
    suspend fun delete(bookKey: String)

    /**
     * The marker-edge-cases round: the conditional delete of
     * [markCopyingUnlessSent]'s mirror. An UPLOAD_SENT or
     * FAILED_PENDING_SCAN row is NOT deleted (the send may still be
     * scanning - the caller then ends it FAILED_PENDING_SCAN); returns the
     * number of deleted rows (1 = a non-marker row was deleted).
     */
    @Query(
        "DELETE FROM server_copies " +
            "WHERE book_key = :bookKey AND status NOT IN ('UPLOAD_SENT', 'FAILED_PENDING_SCAN')",
    )
    suspend fun deleteUnlessMarked(bookKey: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(copy: ServerCopyEntity)

    /**
     * Marks the row COPYING unless the upload marker forbids it (the
     * re-check round on c9de2ab): a row that is UPLOAD_SENT or
     * FAILED_PENDING_SCAN keeps its status - an upload of this book may be
     * in flight or pending its scan, and no caller may reset the marker and
     * send a duplicate. The UPDATE is one atomic statement, so the read and
     * the write of the marker cannot interleave.
     */
    @Query(
        "UPDATE server_copies SET status = 'COPYING' " +
            "WHERE book_key = :bookKey AND status NOT IN ('UPLOAD_SENT', 'FAILED_PENDING_SCAN')",
    )
    suspend fun updateStatusToCopyingUnlessMarked(bookKey: String): Int

    /**
     * The repository-level marker-protecting "start a copy": creates the row
     * when absent and marks it COPYING otherwise, atomically, unless the
     * upload marker forbids it. Returns true when the row is COPYING now
     * (the caller may proceed with a fresh copy) and false when the marker
     * protected it (the caller's request still enqueues the worker, which
     * reads the row and runs poll-only).
     */
    @Transaction
    suspend fun markCopyingUnlessSent(entity: ServerCopyEntity): Boolean {
        insertOrIgnore(entity)
        return updateStatusToCopyingUnlessMarked(entity.bookKey) > 0
    }
}
