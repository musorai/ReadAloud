// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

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

    /**
     * Records a failure without ever overwriting an upload marker (the
     * marker-first ordering invariant; `AbsCopyWorker` server-mismatch
     * pre-check fix). Inserts [copy] when no row exists; on an existing
     * unmarked row updates ONLY `status` (preserving `itemId`, `copiedAt` and
     * the stored title/author/bookId/source); leaves UPLOAD_SENT and
     * FAILED_PENDING_SCAN rows completely untouched (they stay poll-only).
     */
    suspend fun upsertFailureUnlessMarked(copy: ServerCopy)

    /**
     * The conditional delete (the marker-edge-cases round): deletes the row
     * unless it is UPLOAD_SENT or FAILED_PENDING_SCAN (the send may still be
     * scanning - a deleted marker invites a duplicate upload). Returns true
     * when a non-marker row was deleted; false when a marker row survives
     * (the caller then writes FAILED_PENDING_SCAN instead).
     */
    suspend fun deleteUnlessMarked(bookKey: String): Boolean
}