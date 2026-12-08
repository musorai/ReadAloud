package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.SeriesDao
import org.readaloud.app.data.local.db.dao.WorkStateDao
import org.readaloud.app.data.local.db.entity.SeriesBookEntity
import org.readaloud.app.data.local.db.entity.SeriesEntity
import org.readaloud.app.data.local.db.entity.WorkStateEntity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.SeriesBookEntry
import org.readaloud.app.domain.model.TrackedSeries
import org.readaloud.app.domain.model.WorkState
import org.readaloud.app.domain.repository.SeriesRepository

/**
 * Phase 13: Room-backed series tracking. Position labels stay verbatim;
 * invalid stored enums are skipped rather than crashing a list (same
 * lenient policy as the follow/saved-search repositories).
 */
@Singleton
class RoomSeriesRepository @Inject constructor(
    private val seriesDao: SeriesDao,
    private val workStateDao: WorkStateDao,
) : SeriesRepository {

    override fun observeSeries(): Flow<List<TrackedSeries>> =
        seriesDao.observeAll().map { list -> list.mapNotNull { it.toDomain() } }

    override suspend fun get(id: String): TrackedSeries? = seriesDao.get(id)?.toDomain()

    override suspend fun upsertSeries(series: TrackedSeries) {
        seriesDao.upsert(
            SeriesEntity(
                id = series.id,
                source = series.source.name,
                externalId = series.externalId,
                name = series.name,
                updatedAt = series.updatedAt,
            ),
        )
    }

    override suspend fun deleteSeries(id: String) {
        // Membership goes with the series; no orphan rows.
        seriesDao.deleteBooksFor(id)
        seriesDao.deleteSeries(id)
    }

    override fun observeBooks(seriesId: String): Flow<List<SeriesBookEntry>> =
        seriesDao.observeBooks(seriesId).map { list -> list.mapNotNull { it.toDomainOrNull() } }

    override suspend fun replaceBooks(seriesId: String, entries: List<SeriesBookEntry>) {
        seriesDao.replaceBooks(
            seriesId,
            entries.map {
                SeriesBookEntity(
                    seriesId = it.seriesId,
                    bookSource = it.bookSource.name,
                    bookId = it.bookId,
                    position = it.position,
                    orderIndex = it.orderIndex,
                    addedAt = System.currentTimeMillis(),
                )
            },
        )
    }

    override suspend fun upsertBook(entry: SeriesBookEntry) {
        seriesDao.upsertBook(
            SeriesBookEntity(
                seriesId = entry.seriesId,
                bookSource = entry.bookSource.name,
                bookId = entry.bookId,
                position = entry.position,
                orderIndex = entry.orderIndex,
                addedAt = System.currentTimeMillis(),
            ),
        )
    }

    override suspend fun bookEntry(
        seriesId: String,
        bookId: String,
        bookSource: String,
    ): SeriesBookEntry? = seriesDao.getBook(seriesId, bookId, bookSource)?.toDomainOrNull()

    override fun observeWorkStates(): Flow<List<WorkState>> =
        workStateDao.observeAll().map { list -> list.map { it.toDomain() } }

    override suspend fun getWorkState(workKey: String): WorkState? =
        workStateDao.get(workKey)?.toDomain()

    override suspend fun setWorkRead(workKey: String, read: Boolean) {
        if (read) {
            workStateDao.upsert(
                WorkStateEntity(workKey = workKey, readElsewhere = true, updatedAt = System.currentTimeMillis()),
            )
        } else {
            // Un-marking removes the row entirely: reversible, no residue.
            workStateDao.delete(workKey)
        }
    }

    private fun SeriesEntity.toDomain(): TrackedSeries? {
        val bookSource = try {
            BookSource.valueOf(source)
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        return TrackedSeries(id = id, source = bookSource, externalId = externalId, name = name, updatedAt = updatedAt)
    }

    // A row with an invalid stored source is skipped, never relabelled.
    private fun SeriesBookEntity.toDomainOrNull(): SeriesBookEntry? {
        val bookSource = try {
            BookSource.valueOf(bookSource)
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        return SeriesBookEntry(
            seriesId = seriesId,
            bookId = bookId,
            bookSource = bookSource,
            position = position,
            orderIndex = orderIndex,
        )
    }

    private fun WorkStateEntity.toDomain() = WorkState(workKey = workKey, readElsewhere = readElsewhere, updatedAt = updatedAt)
}