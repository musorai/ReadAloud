// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * One row of the scan window (review remediation F8.4, finding M45): a book id
 * seen on a source's unfiltered first page during a complete scan. Sources
 * whose cards carry no `addedAt` (LibriVox, akniga) cannot be compared against
 * the per-source baseline, so this table is their de-duplication record: a
 * book already seen never emits again - not even for a follow created after
 * the scan that first observed it.
 *
 * Rows are the scan's own machinery (never user-owned): pruned by age only
 * (D8), and never written from a failed, partial or cached page.
 */
@Entity(tableName = "scan_seen", primaryKeys = ["source", "book_id"])
data class ScanSeenEntity(
    /** The [org.readaloud.app.domain.model.BookSource] name. */
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    /** When the scan first observed the book on the source's first page. */
    @ColumnInfo(name = "first_seen_at") val firstSeenAt: Long,
    /**
     * When a complete scan LAST saw the book on the page (F8.4 review round):
     * the pruning key, so a book that keeps its page slot is never aged out
     * of the window while it is still being served.
     */
    @ColumnInfo(name = "last_seen_at") val lastSeenAt: Long,
)
