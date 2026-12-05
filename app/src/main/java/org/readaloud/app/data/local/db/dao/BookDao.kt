package org.readaloud.app.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import org.readaloud.app.data.local.db.entity.BookEntity

@Dao
interface BookDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(book: BookEntity)

    @Query("SELECT * FROM books WHERE id = :bookId AND source = :source")
    suspend fun getById(bookId: String, source: String): BookEntity?

    @Query("SELECT * FROM books WHERE is_bookmarked = 1 ORDER BY last_played_at DESC, title ASC")
    fun observeBookmarks(): Flow<List<BookEntity>>

    @Query("UPDATE books SET is_bookmarked = :bookmarked WHERE id = :bookId AND source = :source")
    suspend fun setBookmarked(bookId: String, source: String, bookmarked: Boolean)

    @Query("UPDATE books SET last_played_at = :timestamp WHERE id = :bookId AND source = :source")
    suspend fun touchLastPlayed(bookId: String, source: String, timestamp: Long)

    @Query("UPDATE books SET is_pinned = :pinned WHERE id = :bookId AND source = :source")
    suspend fun setPinned(bookId: String, source: String, pinned: Boolean)

    @Query("DELETE FROM books WHERE id = :bookId AND source = :source")
    suspend fun delete(bookId: String, source: String)

    @Query("SELECT COUNT(*) FROM books WHERE is_bookmarked = 1")
    fun observeBookmarkCount(): Flow<Int>
}