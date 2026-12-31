// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.SeriesBookEntity
import org.readaloud.app.data.local.db.entity.SeriesEntity

@Dao
interface SeriesDao {

    @Query("SELECT * FROM series ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<SeriesEntity>>

    @Query("SELECT * FROM series WHERE id = :id LIMIT 1")
    suspend fun get(id: String): SeriesEntity?

    @Upsert
    suspend fun upsert(series: SeriesEntity)

    @Query("DELETE FROM series WHERE id = :id")
    suspend fun deleteSeries(id: String)

    @Query("SELECT * FROM series_books WHERE series_id = :seriesId ORDER BY order_index ASC")
    fun observeBooks(seriesId: String): Flow<List<SeriesBookEntity>>

    @Query("SELECT * FROM series_books WHERE series_id = :seriesId ORDER BY order_index ASC")
    suspend fun getBooks(seriesId: String): List<SeriesBookEntity>

    @Query("SELECT * FROM series_books WHERE series_id = :seriesId AND book_id = :bookId AND book_source = :bookSource LIMIT 1")
    suspend fun getBook(
        seriesId: String,
        bookId: String,
        bookSource: String,
    ): SeriesBookEntity?

    @Query("DELETE FROM series_books WHERE series_id = :seriesId")
    suspend fun deleteBooksFor(seriesId: String)

    @Upsert
    suspend fun upsertBook(entry: SeriesBookEntity)

    /** Membership replacement is one transaction: delete-then-insert. */
    @Transaction
    suspend fun replaceBooks(seriesId: String, entries: List<SeriesBookEntity>) {
        deleteBooksFor(seriesId)
        entries.forEach { upsertBook(it) }
    }
}