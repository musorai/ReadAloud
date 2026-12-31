// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import org.readaloud.app.data.local.db.dao.OfflineCatalogueDao
import org.readaloud.app.data.local.db.entity.OfflineCatalogueEntry
import org.readaloud.app.data.local.db.dao.LibraryAudioDao
import org.readaloud.app.data.local.db.dao.LibraryImportDao
import org.readaloud.app.data.local.db.dao.PortableRestoreDao
import org.readaloud.app.data.local.db.entity.PortableRestoreJournal
import org.readaloud.app.data.local.db.entity.LibraryAudioResult
import org.readaloud.app.data.local.db.entity.LibraryScanPolicy
import org.readaloud.app.data.local.db.entity.LibraryBookEdit
import org.readaloud.app.data.local.db.entity.LibraryImportBatch
import org.readaloud.app.data.local.db.entity.LibraryImportItem
import org.readaloud.app.data.local.db.dao.BookDao
import org.readaloud.app.data.local.db.dao.ChapterDao
import org.readaloud.app.data.local.db.dao.FollowDao
import org.readaloud.app.data.local.db.dao.SavedSearchDao
import org.readaloud.app.data.local.db.dao.SeriesDao
import org.readaloud.app.data.local.db.dao.EnrichmentDao
import org.readaloud.app.data.local.db.dao.UpdateEventDao
import org.readaloud.app.data.local.db.dao.WorkStateDao
import org.readaloud.app.data.local.db.dao.PlaybackPositionDao
import org.readaloud.app.data.local.db.dao.ScanSeenDao
import org.readaloud.app.data.local.db.dao.SearchCacheDao
import org.readaloud.app.data.local.db.dao.ServerCopyDao
import org.readaloud.app.data.local.db.dao.TrackedWorkDao
import org.readaloud.app.data.local.db.dao.RecommendationFeedbackDao
import org.readaloud.app.data.local.db.dao.ProviderObservationDao
import org.readaloud.app.data.local.db.entity.BookEntity
import org.readaloud.app.data.local.db.entity.ChapterEntity
import org.readaloud.app.data.local.db.entity.FollowEntity
import org.readaloud.app.data.local.db.entity.SavedSearchEntity
import org.readaloud.app.data.local.db.entity.SeriesBookEntity
import org.readaloud.app.data.local.db.entity.SeriesEntity
import org.readaloud.app.data.local.db.entity.EnrichmentEntity
import org.readaloud.app.data.local.db.entity.UpdateEventEntity
import org.readaloud.app.data.local.db.entity.WorkStateEntity
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity
import org.readaloud.app.data.local.db.entity.ScanSeenEntity
import org.readaloud.app.data.local.db.entity.SearchCacheEntity
import org.readaloud.app.data.local.db.entity.ServerCopyEntity
import org.readaloud.app.data.local.db.entity.TrackedWorkEntity
import org.readaloud.app.data.local.db.entity.RecommendationFeedbackEventEntity
import org.readaloud.app.data.local.db.entity.ProviderObservationEntity

@Database(
    entities = [
        BookEntity::class,
        ChapterEntity::class,
        PlaybackPositionEntity::class,
        SearchCacheEntity::class,
        ServerCopyEntity::class,
        FollowEntity::class,
        SavedSearchEntity::class,
        SeriesEntity::class,
        SeriesBookEntity::class,
        WorkStateEntity::class,
        UpdateEventEntity::class,
        EnrichmentEntity::class,
        TrackedWorkEntity::class,
        ScanSeenEntity::class,
        RecommendationFeedbackEventEntity::class,
        ProviderObservationEntity::class,
        LibraryImportBatch::class,
        LibraryImportItem::class,
        LibraryBookEdit::class,
        LibraryAudioResult::class,
        LibraryScanPolicy::class,
        OfflineCatalogueEntry::class,
        PortableRestoreJournal::class,
    ],
    version = 20,
    exportSchema = true,
)
abstract class ReadAloudDatabase : RoomDatabase() {
    abstract fun libraryImportDao(): LibraryImportDao
    abstract fun libraryAudioDao(): LibraryAudioDao
    abstract fun offlineCatalogueDao(): OfflineCatalogueDao
    abstract fun portableRestoreDao(): PortableRestoreDao
    abstract fun bookDao(): BookDao
    abstract fun chapterDao(): ChapterDao
    abstract fun playbackPositionDao(): PlaybackPositionDao
    abstract fun searchCacheDao(): SearchCacheDao
    abstract fun serverCopyDao(): ServerCopyDao
    abstract fun followDao(): FollowDao
    abstract fun savedSearchDao(): SavedSearchDao
    abstract fun seriesDao(): SeriesDao
    abstract fun workStateDao(): WorkStateDao
    abstract fun updateEventDao(): UpdateEventDao
    abstract fun enrichmentDao(): EnrichmentDao
    abstract fun trackedWorkDao(): TrackedWorkDao
    abstract fun scanSeenDao(): ScanSeenDao
    abstract fun recommendationFeedbackDao(): RecommendationFeedbackDao
    abstract fun providerObservationDao(): ProviderObservationDao

    companion object {
        const val NAME = "readaloud.db"
    }
}