package org.readaloud.app.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "chapters",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id", "source"],
            childColumns = ["book_id", "book_source"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("book_id", "book_source")],
)
data class ChapterEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "book_source") val bookSource: String,
    /** 1-based chapter order within the book. */
    val position: Int,
    val title: String,
    @ColumnInfo(name = "audio_url") val audioUrl: String,
    @ColumnInfo(name = "duration_ms") val durationMs: Long?,
    @ColumnInfo(name = "start_offset_ms") val startOffsetMs: Long = 0,
    @ColumnInfo(name = "is_downloaded") val isDownloaded: Boolean = false,
    @ColumnInfo(name = "local_path") val localPath: String? = null,
    @ColumnInfo(name = "downloaded_at") val downloadedAt: Long? = null,
    /** When [audioUrl] was last resolved; used to detect stale URLs (Tasks 3.4/5.5). */
    @ColumnInfo(name = "url_resolved_at") val urlResolvedAt: Long? = null,
    /** Entitlement boundary (Yandex plan R2): locked rows are never playable,
     *  downloadable or copy-eligible; the player queue stops before them. */
    @ColumnInfo(name = "locked") val locked: Boolean = false,
    /** Full track duration when [durationMs] is a capped preview (Yandex partial chapters). */
    @ColumnInfo(name = "full_duration_ms") val fullDurationMs: Long? = null,
)