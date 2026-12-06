package org.readaloud.app.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.FollowDao
import org.readaloud.app.data.local.db.dao.SavedSearchDao
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.dao.ServerCopyDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.data.local.db.entity.FollowEntity
import org.readaloud.app.data.local.db.entity.SavedSearchEntity
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.local.db.entity.ServerCopyEntity

@Database(
    entities = [
        BookEntity::class,
        ChapterEntity::class,
        PlaybackPositionEntity::class,
        SearchCacheEntity::class,
        ServerCopyEntity::class,
        FollowEntity::class,
        SavedSearchEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class ReadAloudDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun chapterDao(): ChapterDao
    abstract fun playbackPositionDao(): PlaybackPositionDao
    abstract fun searchCacheDao(): SearchCacheDao
    abstract fun serverCopyDao(): ServerCopyDao
    abstract fun followDao(): FollowDao
    abstract fun savedSearchDao(): SavedSearchDao

    companion object {
        const val NAME = "readaloud.db"
    }
}