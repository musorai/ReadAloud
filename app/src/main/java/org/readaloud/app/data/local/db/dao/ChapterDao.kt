// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity

@Dao
interface ChapterDao {

    /**
     * Persistence integrity (review remediation plan F1.2, finding C1): INSERT
     * OR IGNORE never resets a row's download state; the fields of an existing
     * row are refreshed through [updateChapterFields] only.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(chapter: ChapterEntity)

    /**
     * Refreshes the provider-owned fields of an existing row, scoped to the
     * book (id alone is not enough: ids can repeat across books). Download
     * state (is_downloaded, local_path, downloaded_at) is NOT written here:
     * only its targeted setter [updateDownloadStatus] may touch it. An absent
     * url_resolved_at is kept: a re-cache carrying no resolution stamp must
     * not erase the stored one.
     */
    @Query(
        """
        UPDATE chapters SET
            position = :position,
            title = :title,
            audio_url = :audioUrl,
            duration_ms = :durationMs,
            start_offset_ms = :startOffsetMs,
            url_resolved_at = COALESCE(:urlResolvedAt, url_resolved_at),
            locked = :locked,
            full_duration_ms = :fullDurationMs,
            is_stale = 0
        WHERE id = :chapterId AND book_id = :bookId AND book_source = :source
        """,
    )
    suspend fun updateChapterFields(
        bookId: String,
        source: String,
        chapterId: String,
        position: Int,
        title: String,
        audioUrl: String,
        durationMs: Long?,
        startOffsetMs: Long,
        urlResolvedAt: Long?,
        locked: Boolean,
        fullDurationMs: Long?,
    )

    /**
     * Marks the named kept-stale rows (F2 review findings 5/6): their ids left
     * the source's listing but they stay for the F4.6 reconciler because they
     * are downloaded. The visible-chapters read path and the continue-listing
     * JOIN aggregates exclude them exactly. The caller chunks the `IN` to stay
     * under the platform's host variable limit.
     */
    @Query(
        """
        UPDATE chapters SET is_stale = 1
        WHERE book_id = :bookId AND book_source = :source AND id IN (:ids)
        """,
    )
    suspend fun markStale(bookId: String, source: String, ids: List<String>)

    /**
     * Deletes the named stale rows of the book, but only rows the user owns
     * nothing on (is_downloaded = 0): a downloaded chapter whose id left the
     * source's listing stays, for the F4.6 reconciler or an explicit user
     * delete. The CALLER computes the stale set in Kotlin; the positive
     * `IN` here is chunked by the caller to stay under the platform's host
     * variable limit - a NOT IN over chunks would wipe the other chunks' rows.
     */
    @Query(
        """
        DELETE FROM chapters
        WHERE book_id = :bookId AND book_source = :source
            AND is_downloaded = 0 AND id IN (:ids)
        """,
    )
    suspend fun deleteStaleNotDownloaded(bookId: String, source: String, ids: List<String>)

    /**
     * The chapter re-cache entry point (the C1 fix). Insert new rows, refresh
     * the provider-owned fields of existing ones, drop stale rows that carry
     * no download state. An EMPTY list is a no-op: it never means "delete
     * everything" (a failed parse or a temporarily non-playable page must not
     * wipe a book's chapters). Never touches files.
     *
     * Non-schema cross-owner PK honesty (Phase 0): `chapters.id` is still a
     * single-column PRIMARY KEY until Phase 1A's `instance_id` migration. If an
     * incoming chapter's `id` already belongs to a DIFFERENT `(book_id,
     * book_source)`, we NEVER delete, overwrite or insert over that owner's row
     * (that would destroy the other book's download state/metadata): the
     * collision is logged with `Log.w` and this chapter is skipped for this
     * book, while every non-colliding chapter of this book caches normally.
     * `updateChapterFields` also stays scoped by `(id, book_id, book_source)`.
     *
     * The stale set is computed in Kotlin from the persisted rows (persisted
     * ids minus incoming ids): chunked NOT IN deletes would destroy the rows
     * of the other chunks on any book with more chapters than the chunk size.
     */
    @Transaction
    suspend fun cacheChapters(bookId: String, source: String, chapters: List<ChapterEntity>) {
        if (chapters.isEmpty()) return
        for (chapter in chapters) {
            val owner = findChapterOwner(chapter.id)
            if (owner != null && (owner.bookId != bookId || owner.bookSource != source)) {
                android.util.Log.w(
                    "ChapterDao",
                    "chapter PK collision: ${chapter.id} of $source/$bookId is already owned by " +
                        "${owner.bookSource}/${owner.bookId}; skipping cross-owner row write",
                )
                continue
            }
            insertOrIgnore(chapter)
            updateChapterFields(
                bookId = bookId,
                source = source,
                chapterId = chapter.id,
                position = chapter.position,
                title = chapter.title,
                audioUrl = chapter.audioUrl,
                durationMs = chapter.durationMs,
                startOffsetMs = chapter.startOffsetMs,
                urlResolvedAt = chapter.urlResolvedAt,
                locked = chapter.locked,
                fullDurationMs = chapter.fullDurationMs,
            )
        }
        val incoming = chapters.mapTo(mutableSetOf()) { it.id }
        val stale = getChapters(bookId, source).filter { it.id !in incoming }
        stale.chunked(SQL_VARIABLE_CHUNK).forEach { chunk ->
            deleteStaleNotDownloaded(bookId, source, chunk.map { it.id })
        }
        // The stale rows that survive (downloaded: the F4.6 reconciler or an
        // explicit user delete owns them) are MARKED, so the visible-chapters
        // read path and the continue-listing JOIN aggregates can exclude them
        // exactly (F2 review findings 5/6) without guessing freshness.
        val keptStale = stale.filter { it.isDownloaded }.map { it.id }
        keptStale.chunked(SQL_VARIABLE_CHUNK).forEach { chunk ->
            markStale(bookId, source, chunk)
        }
    }

    @Query("SELECT * FROM chapters WHERE book_id = :bookId AND book_source = :source ORDER BY position ASC")
    fun observeChapters(bookId: String, source: String): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters WHERE book_id = :bookId AND book_source = :source ORDER BY position ASC")
    suspend fun getChapters(bookId: String, source: String): List<ChapterEntity>

    /**
     * The rows the BookCache read-back returns: the CURRENT listing's rows
     * only. Stale kept-downloaded rows are excluded here, so cached details
     * and the offline queue can never carry a duplicate or dead chapter (F2
     * review findings 5/6). Download/worker paths use [getChapters]: they
     * must still see the stale rows' files.
     */
    @Query(
        """
        SELECT * FROM chapters
        WHERE book_id = :bookId AND book_source = :source AND is_stale = 0
        ORDER BY position ASC
        """,
    )
    suspend fun getVisibleChapters(bookId: String, source: String): List<ChapterEntity>

    /**
     * Moves a stale downloaded row's file link to the VISIBLE row that
     * describes the same chapter (F4.6): after an id re-scan (Internet
     * Archive file names, ABS inos, shrunk akniga lists) the re-cache keeps
     * the downloaded row only as a hidden stale marker, so the file would be
     * reachable through nothing the user can see. When a visible row of the
     * same book matches the stale row on position AND title, the link moves:
     * the visible row becomes downloaded with the stale row's path and
     * download date, the stale row's flags clear (the row itself stays for
     * the history the re-cache owns). Rows already linked stay untouched, and
     * a visible row is claimed by at most one stale row.
     */
    @Transaction
    suspend fun reattachStaleDownloadLinks(bookId: String, source: String) {
        val rows = getChapters(bookId, source)
        val visible = rows.filter { !it.isStale }
        val claimed = mutableSetOf<String>()
        rows.filter { it.isStale && it.isDownloaded && it.localPath != null }.forEach { stale ->
            val match = visible.firstOrNull { candidate ->
                !candidate.isDownloaded && candidate.id !in claimed &&
                    candidate.position == stale.position && candidate.title == stale.title
            } ?: return@forEach
            claimed.add(match.id)
            updateDownloadStatus(
                chapterId = match.id,
                bookId = bookId,
                source = source,
                downloaded = true,
                localPath = stale.localPath,
                timestamp = stale.downloadedAt ?: System.currentTimeMillis(),
            )
            updateDownloadStatus(
                chapterId = stale.id,
                bookId = bookId,
                source = source,
                downloaded = false,
                localPath = null,
                timestamp = 0L,
            )
        }
    }

    @Query("SELECT * FROM chapters WHERE id = :chapterId AND book_id = :bookId AND book_source = :source")
    suspend fun getChapter(chapterId: String, bookId: String, source: String): ChapterEntity?

    /** The current owning (book_id, book_source) of a global chapter PK, for collision diagnostics. */
    @Query("SELECT book_id, book_source FROM chapters WHERE id = :chapterId LIMIT 1")
    suspend fun findChapterOwner(chapterId: String): ChapterOwner?

    /** Every flagged row across books - the reconciler's missing-file pass (F4.6). */
    @Query("SELECT * FROM chapters WHERE is_downloaded = 1")
    suspend fun getDownloadedRows(): List<ChapterEntity>

    /**
     * Marks the whole unit downloaded in ONE transaction (F4.1/F4.4): all rows
     * of a unit share local_path, and a delete racing the worker must never
     * observe a half-marked unit. Runs under the per-book [DownloadLocks] lock
     * together with the worker's isStopped check and the rename. Scoped by
     * `(bookId, source)` so a colliding chapter id of another book is never flagged.
     */
    @Transaction
    suspend fun markUnitDownloaded(bookId: String, source: String, ids: List<String>, localPath: String, timestamp: Long) {
        ids.forEach { id ->
            updateDownloadStatus(
                chapterId = id,
                bookId = bookId,
                source = source,
                downloaded = true,
                localPath = localPath,
                timestamp = timestamp,
            )
        }
    }

    @Query(
        """
        UPDATE chapters
        SET is_downloaded = :downloaded,
            local_path = :localPath,
            downloaded_at = CASE WHEN :downloaded THEN :timestamp ELSE NULL END
        WHERE id = :chapterId AND book_id = :bookId AND book_source = :source
        """
    )
    suspend fun updateDownloadStatus(
        chapterId: String,
        bookId: String,
        source: String,
        downloaded: Boolean,
        localPath: String?,
        timestamp: Long,
    )

    @Query(
        """
        UPDATE chapters
        SET audio_url = :audioUrl, url_resolved_at = :resolvedAt
        WHERE id = :chapterId AND book_id = :bookId AND book_source = :source
        """
    )
    suspend fun updateAudioUrl(
        chapterId: String,
        bookId: String,
        source: String,
        audioUrl: String,
        resolvedAt: Long,
    )

    @Query("SELECT COUNT(*) FROM chapters WHERE book_id = :bookId AND book_source = :source AND is_downloaded = 1")
    suspend fun countDownloaded(bookId: String, source: String): Int

    @Query("DELETE FROM chapters WHERE book_id = :bookId AND book_source = :source")
    suspend fun deleteForBook(bookId: String, source: String)

    /**
     * Clears the download state of every chapter row of the book while KEEPING
     * the rows: the cached titles/positions/URLs back Continue Listening
     * progress and offline detail views after a download deletion.
     */
    @Query(
        """
        UPDATE chapters
        SET is_downloaded = 0, local_path = NULL, downloaded_at = NULL
        WHERE book_id = :bookId AND book_source = :source
        """,
    )
    suspend fun clearDownloadState(bookId: String, source: String)

    @Query("SELECT * FROM chapters WHERE is_downloaded = 1 ORDER BY downloaded_at ASC")
    fun observeAllDownloaded(): Flow<List<ChapterEntity>>

    @Query("SELECT * FROM chapters")
    fun observeAllChapters(): Flow<List<ChapterEntity>>

    @Query(
        """
        SELECT b.* FROM books b
        JOIN chapters c ON c.book_id = b.id AND c.book_source = b.source
        WHERE c.is_downloaded = 1
        GROUP BY b.id, b.source
        ORDER BY MAX(c.downloaded_at) DESC
        """
    )
    fun observeBooksWithDownloads(): Flow<List<BookEntity>>

    /**
     * Per-book download aggregate in ONE SQL statement (review remediation
     * plan F4.7, finding M24): the row count, the downloaded count and the
     * book itself, replacing the old every-chapter-of-every-book Kotlin join.
     * Stale kept rows (hidden after an id re-scan, F2) never count as
     * separate chapters here: the visible listing is what the totals describe.
     * Only books with at least one downloaded row are listed (a stale row
     * keeps the book listed until the reconciler re-attaches its file), most
     * recent download first.
     */
    @Query(
        """
        SELECT b.*,
            COUNT(CASE WHEN c.is_stale = 0 AND c.locked = 0 THEN 1 END) AS totalChapters,
            SUM(CASE WHEN c.is_stale = 0 AND c.locked = 0 AND c.is_downloaded = 1 THEN 1 ELSE 0 END) AS downloadedChapters
        FROM books b
        JOIN chapters c ON c.book_id = b.id AND c.book_source = b.source
        WHERE EXISTS (
            SELECT 1 FROM chapters d
            WHERE d.book_id = b.id AND d.book_source = b.source AND d.is_downloaded = 1
        )
        GROUP BY b.id, b.source
        ORDER BY MAX(c.downloaded_at) DESC
        """,
    )
    fun observeBookDownloadAggregates(): Flow<List<BookDownloadAggregate>>

    /**
     * One row per DISTINCT downloaded path per book (F4.1/F4.7): chapters of a
     * unit share one file, so storage accounting sums THESE, not rows - the
     * pre-F4 code counted a shared file once per chapter (finding C4).
     */
    @Query(
        """
        SELECT book_id, book_source, local_path, MIN(downloaded_at) AS downloadedAt
        FROM chapters
        WHERE is_downloaded = 1 AND local_path IS NOT NULL
        GROUP BY book_id, book_source, local_path
        """,
    )
    fun observeDownloadedDistinctPaths(): Flow<List<DownloadedPathRow>>

    /** Every distinct downloaded path across all books, for the storage total. */
    @Query(
        """
        SELECT DISTINCT local_path FROM chapters
        WHERE is_downloaded = 1 AND local_path IS NOT NULL
        """,
    )
    fun observeAllDistinctPaths(): Flow<List<String>>

    /** Books with at least one downloaded row, counted in SQL (F4.7). */
    @Query(
        """
        SELECT COUNT(*) FROM (
            SELECT DISTINCT book_id, book_source FROM chapters WHERE is_downloaded = 1
        )
        """,
    )
    fun observeDownloadedBookCount(): Flow<Int>

    private companion object {
        /** Stays well under the platform's 999 host variables per statement. */
        const val SQL_VARIABLE_CHUNK = 500
    }
}

/** The F4.7 per-book aggregate row of [ChapterDao.observeBookDownloadAggregates]. */
data class BookDownloadAggregate(
    @androidx.room.Embedded val book: BookEntity,
    val totalChapters: Int,
    val downloadedChapters: Int,
)

/** One distinct downloaded file path of a book (F4.1/F4.7 storage accounting). */
data class DownloadedPathRow(
    @androidx.room.ColumnInfo(name = "book_id") val bookId: String,
    @androidx.room.ColumnInfo(name = "book_source") val bookSource: String,
    @androidx.room.ColumnInfo(name = "local_path") val localPath: String,
    val downloadedAt: Long?,
)

/** Owning `(book_id, book_source)` of a chapter PK ([ChapterDao.findChapterOwner]). */
data class ChapterOwner(
    @androidx.room.ColumnInfo(name = "book_id") val bookId: String,
    @androidx.room.ColumnInfo(name = "book_source") val bookSource: String,
)
