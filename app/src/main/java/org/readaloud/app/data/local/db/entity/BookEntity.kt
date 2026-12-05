package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Cached/landmarked book. Composite primary key (id, source) because IDs are only
 * unique within a source (LibriVox project id vs akniga book id can collide).
 * [source] is stored as the BookSource enum name.
 */
@Entity(tableName = "books", primaryKeys = ["id", "source"])
data class BookEntity(
    val id: String,
    @ColumnInfo(name = "source") val source: String,
    val title: String,
    val author: String,
    val genre: String?,
    val description: String?,
    @ColumnInfo(name = "cover_url") val coverUrl: String?,
    @ColumnInfo(name = "duration_ms") val durationMs: Long?,
    @ColumnInfo(name = "source_url") val sourceUrl: String? = null,
    @ColumnInfo(name = "is_bookmarked") val isBookmarked: Boolean = false,
    @ColumnInfo(name = "is_pinned") val isPinned: Boolean = false,
    @ColumnInfo(name = "last_played_at") val lastPlayedAt: Long? = null,
    @ColumnInfo(name = "cached_at") val cachedAt: Long? = null,
)