// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.domain.model.SourcePage
import org.readaloud.app.domain.model.normalizeUsGb
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.ExternalChartsLoader
import org.readaloud.app.util.DiscoveryClock

/**
 * Coordinates source-scoped discovery pools across all consumers. A per-key
 * mutex makes concurrent loads single-flight, while non-empty successes stay
 * fresh for 30 minutes. Failures and empty results are never cached.
 */
@Singleton
class DiscoverPoolRepository @Inject constructor(
    private val charts: ExternalChartsLoader,
    private val bookRepository: BookRepository,
    private val clock: DiscoveryClock,
) {
    private val audibleMutexes = ConcurrentHashMap<String, Mutex>()
    private val audibleCache = ConcurrentHashMap<String, CachedPool<List<PopularRanking.Ranked.ChartRanked>>>()

    private val appleMutexes = ConcurrentHashMap<String, Mutex>()
    private val appleCache = ConcurrentHashMap<String, CachedPool<List<ExternalListing>>>()

    private val litresMutexes = ConcurrentHashMap<Int, Mutex>()
    private val litresCache = ConcurrentHashMap<Int, CachedPool<SourcePage>>()

    private val audibleGenreMutex = Mutex()
    private val audibleGenreCache = ConcurrentHashMap<String, CachedPool<List<PopularRanking.Ranked.ChartRanked>>>()

    private data class CachedPool<T>(val fetchedAtEpochMs: Long, val value: T)

    suspend fun audibleNative(
        market: String,
        forceRefresh: Boolean = false,
    ): List<PopularRanking.Ranked.ChartRanked> {
        val key = normalizeUsGb(market)
        return audibleMutexes.computeIfAbsent(key) { Mutex() }.withLock {
            val now = clock.nowEpochMs()
            val cached = audibleCache[key]
            if (!forceRefresh && cached != null &&
                now - cached.fetchedAtEpochMs < TTL_MS && cached.value.isNotEmpty()
            ) {
                return@withLock cached.value
            }
            val result = charts.loadNative(key)
            if (result.isNotEmpty()) audibleCache[key] = CachedPool(now, result)
            result
        }
    }

    suspend fun appleRatings(
        market: String,
        forceRefresh: Boolean = false,
    ): List<ExternalListing> {
        val key = normalizeUsGb(market)
        return appleMutexes.computeIfAbsent(key) { Mutex() }.withLock {
            val now = clock.nowEpochMs()
            val cached = appleCache[key]
            if (!forceRefresh && cached != null &&
                now - cached.fetchedAtEpochMs < TTL_MS && cached.value.isNotEmpty()
            ) {
                return@withLock cached.value
            }
            val result = charts.loadRatings(ExternalProviderId.APPLE_BOOKS, key)
            if (result.isNotEmpty()) appleCache[key] = CachedPool(now, result)
            result
        }
    }

    suspend fun litresPopularFree(page: Int = 0, forceRefresh: Boolean = false): SourcePage =
        litresMutexes.computeIfAbsent(page) { Mutex() }.withLock {
            val now = clock.nowEpochMs()
            val cached = litresCache[page]
            if (!forceRefresh && cached != null &&
                now - cached.fetchedAtEpochMs < TTL_MS && cached.value.books.isNotEmpty()
            ) {
                return@withLock cached.value
            }
            val result = bookRepository.getPopularFreeFeed(BookSource.LITRES, page)
            if (result.books.isNotEmpty()) litresCache[page] = CachedPool(now, result)
            result
        }

    /** Shared interest-filtered Audible top-rated pool for selected canonical genres (30-min cache). */
    suspend fun audibleGenreTopRated(
        genreIds: List<String>,
        market: String,
        forceRefresh: Boolean = false,
    ): List<PopularRanking.Ranked.ChartRanked> {
        val orderedIds = genreIds.distinct().filter { org.readaloud.app.domain.model.InterestGenreMatcher.audibleCategoryId(it) != null }.take(6)
        if (orderedIds.isEmpty()) return emptyList()
        val cacheKey = orderedIds.sorted().joinToString("|") + "@" + market
        return audibleGenreMutex.withLock {
            val now = clock.nowEpochMs()
            val cached = audibleGenreCache[cacheKey]
            if (!forceRefresh && cached != null && now - cached.fetchedAtEpochMs < TTL_MS) {
                return@withLock cached.value
            }
            val merged = kotlinx.coroutines.supervisorScope {
                val deferred = orderedIds.map { id ->
                    async(kotlinx.coroutines.Dispatchers.Default) {
                        try {
                            charts.loadGenreTopRated(id, market)
                        } catch (c: kotlinx.coroutines.CancellationException) {
                            throw c
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }
                deferred.flatMap { it.await() }
            }.filter { it.listing.rating?.isPublished() == true }
                .distinctBy { it.listing.listingId }
                .mapIndexed { index, row -> row.copy(measure = PopularRanking.Measure.AUDIBLE_TOP_RATED, feedPosition = index) }
            if (merged.isNotEmpty()) audibleGenreCache[cacheKey] = CachedPool(now, merged)
            merged
        }
    }

    /** Clears all in-memory pool caches under the per-key mutexes so no in-flight write lands after clear. */
    suspend fun invalidateAll() {
        audibleMutexes.values.forEach { mutex -> mutex.withLock { audibleCache.clear() } }
        appleMutexes.values.forEach { mutex -> mutex.withLock { appleCache.clear() } }
        litresMutexes.values.forEach { mutex -> mutex.withLock { litresCache.clear() } }
        audibleGenreMutex.withLock { audibleGenreCache.clear() }
    }

    private companion object {
        const val TTL_MS = 30 * 60 * 1000L
    }
}
