package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import org.readaloud.app.domain.model.ServerCopy

interface ServerCopyRepository {
    fun observeCopies(): Flow<List<ServerCopy>>
    suspend fun get(bookKey: String): ServerCopy?
    suspend fun upsert(copy: ServerCopy)
    suspend fun delete(bookKey: String)

    /**
     * Marks the copy COPYING unless the upload marker forbids it (the
     * re-check round on c9de2ab): a row that is UPLOAD_SENT or
     * FAILED_PENDING_SCAN keeps its status - an upload of this book may be
     * in flight or pending its scan, and no Retry/Both/Copy request may
     * reset the marker (that is what defeated the marker from outside the
     * worker). The row is created when absent. Returns true when the row is
     * COPYING now; false when the marker protected it and the caller's
     * request must run poll-only (which the worker does by reading the row).
     */
    suspend fun markCopyingUnlessSent(copy: ServerCopy): Boolean
}