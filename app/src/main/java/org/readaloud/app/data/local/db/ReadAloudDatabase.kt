package org.readaloud.app.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity
import org.readaloud.app.data.local.db.entity.SearchCacheEntity

@Database(
    entities = [
        BookEntity::class,
        ChapterEntity::class,
        PlaybackPositionEntity::class,
        SearchCacheEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class ReadAloudDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun chapterDao(): ChapterDao
    abstract fun playbackPositionDao(): PlaybackPositionDao
    abstract fun searchCacheDao(): SearchCacheDao

    companion object {
        const val NAME = "readaloud.db"
    }
}