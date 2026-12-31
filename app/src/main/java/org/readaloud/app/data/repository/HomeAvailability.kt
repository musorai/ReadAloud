// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.readaloud.app.domain.model.*
import org.readaloud.app.domain.repository.DiscoveryRepository
import org.readaloud.app.util.catching

/** Only anonymous chart rows can create these probes. Neither imports, search history,
 * saved searches nor the user's library can supply a query. */
@Singleton
class HomeAvailability @Inject constructor(private val discovery: DiscoveryRepository) {
    private data class Key(
        val provider: ExternalProviderId, val marketplace: String, val listing: String, val language: String?,
        val title: String, val author: String?, val source: BookSource, val matcher: Int = 1,
    )
    private data class Hit(val found: List<Book>, val expires: Long)
    private val cache = LinkedHashMap<Key, Hit>()
    private val running = java.util.concurrent.ConcurrentHashMap<Key, CompletableDeferred<Unit>>()
    private val slots = Semaphore(2)
    private val refresh = kotlinx.coroutines.sync.Mutex()
    private fun key(row: ExternalListing, source: BookSource) =
        Key(row.provider, row.storefront, row.listingId, row.language, row.title, row.author, source)

    @Synchronized
    private fun fresh(key: Key, now: Long): List<Book>? = cache[key]?.takeIf { it.expires > now }?.found

    @Synchronized
    private fun remember(key: Key, books: List<Book>, now: Long) {
        if (cache.size >= 128) cache.remove(cache.keys.first())
        cache[key] = Hit(books, now + if (books.isEmpty()) 5 * 60_000L else 30 * 60_000L)
    }

    fun candidates(row: ExternalListing, enabled: Collection<BookSource>, now: Long = System.currentTimeMillis()) =
        enabled.flatMap { fresh(key(row, it), now).orEmpty() }

    /** A foreground lookup joins only calls already in flight for its exact
     * public edition. It can then immediately dispatch the other sources. */
    suspend fun observed(
        row: ExternalListing,
        sources: Collection<BookSource>,
        now: () -> Long = System::currentTimeMillis,
    ): Map<BookSource, List<Book>> = buildMap {
        for (source in sources) {
            val k = key(row, source)
            running[k]?.await()
            fresh(k, now())?.let { put(source, it) }
        }
    }

    suspend fun check(
        charts: List<PopularRanking.Ranked.ChartRanked>,
        enabled: Set<BookSource>,
        local: List<Book> = emptyList(),
        onChecked: (ExternalListing, List<Book>, Boolean) -> Unit = { _, _, _ -> },
        now: () -> Long = System::currentTimeMillis,
    ): Map<ExternalListing, List<Book>> {
        refresh.lock()
        try {
            // Interleave shelves by visible rank, coalescing duplicate editions.
            val targets = charts.sortedBy { it.feedPosition }.map { it.listing }
                .filter { it.provider == ExternalProviderId.AUDIBLE && it.title.isNotBlank() && !it.author.isNullOrBlank() }
                .distinctBy { Triple(it.storefront, WorkIdentity.normalizeTitle(it.title), SeriesCrossMatcher.authorTokens(it.author)) }
                .take(5)
            val sources = enabled.intersect(DiscoveryAccess.STRUCTURAL_FULL)
            val matches = linkedMapOf<ExternalListing, List<Book>>()
            for (row in targets) {
                val available = local.filter {
                    it.source in sources && !it.offlineMetadata && it.author.isNotBlank() &&
                        WorkIdentity.matches(row.title, row.author, it.title, it.author)
                }
                if (available.isNotEmpty()) {
                    matches[row] = available
                    onChecked(row, available, false)
                    continue
                }
                // Submit at most two provider calls at once. Detail lookups share the
                // repository's two permits and can run ahead of the next chunk.
                for (batch in sources.chunked(2)) coroutineScope {
                    batch.map { source -> async {
                        val k = key(row, source)
                        if (fresh(k, now()) != null) return@async
                        val finished = CompletableDeferred<Unit>()
                        running[k] = finished
                        try {
                            val response = slots.withPermit {
                                catching { discovery.findAvailability(DiscoveryQuery(
                                    text = row.title, sources = listOf(source), languagesAll = true, includeEntities = false,
                                )) }.getOrNull()
                            } ?: return@async
                            if (response.cached || response.fromCache || response.partialPages ||
                                response.outcomes.singleOrNull { it.source == source }?.status != SourceStatus.OK
                            ) return@async
                            val books = response.rawRecordings.ifEmpty { response.books }.filter {
                                it.source == source && !it.offlineMetadata && it.author.isNotBlank() &&
                                    WorkIdentity.matches(row.title, row.author, it.title, it.author)
                            }
                            if (books.isNotEmpty() || !response.hasMore) remember(k, books, now())
                        } finally {
                            running.remove(k)
                            finished.complete(Unit)
                        }
                    } }.awaitAll()
                }
                val checked = now()
                val found = candidates(row, sources, checked)
                matches[row] = found
                onChecked(row, found, sources.any { fresh(key(row, it), checked) == null })
            }
            return matches
        } finally {
            refresh.unlock()
        }
    }
}
