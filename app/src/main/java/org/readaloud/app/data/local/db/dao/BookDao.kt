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

@Dao
interface BookDao {

    /**
     * Persistence integrity (review remediation plan F1.1, finding C1): the old
     * `upsert` was INSERT OR REPLACE, and REPLACE is delete-then-insert, so a
     * book re-cache destroyed its chapters (chapters ON DELETE CASCADE) and
     * reset the user-owned flag columns. INSERT OR IGNORE never touches an
     * existing row; metadata changes go through [updateMetadata], flags only
     * through their targeted setters.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(book: BookEntity)

    /**
     * Targeted metadata update over an existing row: metadata columns only,
     * never is_bookmarked, is_pinned or last_played_at (they have targeted
     * setters). The enrichment work key and the stable first-observed date
     * survive a re-cache that carries nulls: an incoming NULL work_key keeps
     * the stored one, and first_seen_at is only stamped while still NULL.
     */
    @Query(
        """
        UPDATE books SET
            title = :title,
            author = :author,
            genre = :genre,
            description = :description,
            cover_url = :coverUrl,
            duration_ms = :durationMs,
            source_url = :sourceUrl,
            cached_at = :cachedAt,
            language = :language,
            language_native = :languageNative,
            narrator = :narrator,
            narration_type = :narrationType,
            genres = :genres,
            series_name = :seriesName,
            series_id = :seriesId,
            series_position = :seriesPosition,
            published_year = :publishedYear,
            release_date = :releaseDate,
            added_at = :addedAt,
            work_key = COALESCE(:workKey, work_key),
            first_seen_at = COALESCE(first_seen_at, :firstSeenAt)
        WHERE id = :id AND source = :source
        """,
    )
    suspend fun updateMetadata(
        id: String,
        source: String,
        title: String,
        author: String,
        genre: String?,
        description: String?,
        coverUrl: String?,
        durationMs: Long?,
        sourceUrl: String?,
        cachedAt: Long?,
        language: String?,
        languageNative: String?,
        narrator: String?,
        narrationType: String?,
        genres: String?,
        seriesName: String?,
        seriesId: String?,
        seriesPosition: String?,
        publishedYear: Int?,
        releaseDate: Long?,
        addedAt: Long?,
        workKey: String?,
        firstSeenAt: Long?,
    )

    /**
     * The re-cache entry point (the C1 fix): insert a new row with the flags it
     * carries (defaults for a fresh cache), refresh metadata on an existing
     * one, user-owned fields untouched. One transaction so a concurrent reader
     * never sees a half-written book.
     */
    @Transaction
    suspend fun cacheMetadata(book: BookEntity) {
        insertOrIgnore(book)
        updateMetadata(
            id = book.id,
            source = book.source,
            title = book.title,
            author = book.author,
            genre = book.genre,
            description = book.description,
            coverUrl = book.coverUrl,
            durationMs = book.durationMs,
            sourceUrl = book.sourceUrl,
            cachedAt = book.cachedAt,
            language = book.language,
            languageNative = book.languageNative,
            narrator = book.narrator,
            narrationType = book.narrationType,
            genres = book.genres,
            seriesName = book.seriesName,
            seriesId = book.seriesId,
            seriesPosition = book.seriesPosition,
            publishedYear = book.publishedYear,
            releaseDate = book.releaseDate,
            addedAt = book.addedAt,
            workKey = book.workKey,
            firstSeenAt = book.firstSeenAt,
        )
    }

    @Query("SELECT * FROM books WHERE id = :bookId AND source = :source")
    suspend fun getById(bookId: String, source: String): BookEntity?

    @Query("SELECT * FROM books WHERE source = :source AND id IN (:ids) AND (:includeUnkeyed OR work_key IS NOT NULL)")
    suspend fun getByIds(ids: List<String>, source: String, includeUnkeyed: Boolean = false): List<BookEntity>

    @Query("SELECT * FROM books WHERE is_bookmarked = 1 ORDER BY last_played_at DESC, title ASC")
    fun observeBookmarks(): Flow<List<BookEntity>>

    @Query("UPDATE books SET is_bookmarked = :bookmarked WHERE id = :bookId AND source = :source")
    suspend fun setBookmarked(bookId: String, source: String, bookmarked: Boolean)

    @Query("UPDATE books SET last_played_at = :timestamp WHERE id = :bookId AND source = :source")
    suspend fun touchLastPlayed(bookId: String, source: String, timestamp: Long)

    @Query("UPDATE books SET is_pinned = :pinned WHERE id = :bookId AND source = :source")
    suspend fun setPinned(bookId: String, source: String, pinned: Boolean)

    /**
     * Targeted enrichment write-back (review remediation plan F1.4): sets ONLY
     * the work key, so a re-cache of metadata elsewhere can never resurrect the
     * old value the update would have raced with.
     */
    @Query("UPDATE books SET work_key = :workKey WHERE id = :bookId AND source = :source")
    suspend fun setWorkKey(bookId: String, source: String, workKey: String)

    /** Discovery book view (design 5): recordings of one verified work. */
    @Query("SELECT * FROM books WHERE work_key = :workKey")
    suspend fun getByWorkKey(workKey: String): List<BookEntity>

    /**
     * Candidate lookup by title (discovery design 5: private/local seeds may
     * match cached public data locally). Candidates stay UNGROUPED until
     * verified — the caller applies the conservative identity rule.
     */
    @Query("SELECT * FROM books WHERE LOWER(title) = LOWER(:title)")
    suspend fun getByTitle(title: String): List<BookEntity>

    @Query("DELETE FROM books WHERE id = :bookId AND source = :source")
    suspend fun delete(bookId: String, source: String)

    @Query("SELECT COUNT(*) FROM books WHERE is_bookmarked = 1")
    fun observeBookmarkCount(): Flow<Int>
}
