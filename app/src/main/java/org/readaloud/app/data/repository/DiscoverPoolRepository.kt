package org.readaloud.app.data.repository

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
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

    /** Clears all in-memory pool caches under the per-key mutexes so no in-flight write lands after clear. */
    suspend fun invalidateAll() {
        audibleMutexes.values.forEach { mutex -> mutex.withLock { audibleCache.clear() } }
        appleMutexes.values.forEach { mutex -> mutex.withLock { appleCache.clear() } }
        litresMutexes.values.forEach { mutex -> mutex.withLock { litresCache.clear() } }
    }

    private companion object {
        const val TTL_MS = 30 * 60 * 1000L
    }
}
