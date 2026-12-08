package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults

/**
 * The unified catalogue boundary (unified catalogue design section 7):
 * search and browse compose the enabled sources with bounded concurrency
 * and deterministic merging. Provider boundaries stay behind it.
 */
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

interface DiscoveryRepository {
    suspend fun search(query: DiscoveryQuery): DiscoveryResults

    /**
     * B3 (owner decision): streams per-source snapshots - one [DiscoveryResults]
     * per finished source (books merged so far, outcomes for the finished
     * sources, [org.readaloud.app.domain.model.DiscoveryResults.pendingSources]
     * for the rest), and a final emission identical to [search]. The default
     * wraps [search] for callers that have not migrated.
     */
    fun searchStream(query: DiscoveryQuery): Flow<DiscoveryResults> =
        flow { emit(search(query)) }

    /** Sources enabled for discovery right now (settings-resolved). */
    suspend fun enabledSources(): List<BookSource>
}
