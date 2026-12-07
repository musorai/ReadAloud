package org.readaloud.app.domain.repository

import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryQuery
import org.readaloud.app.domain.model.DiscoveryResults

/**
 * The unified catalogue boundary (unified catalogue design section 7):
 * search and browse compose the enabled sources with bounded concurrency
 * and deterministic merging. Provider boundaries stay behind it.
 */
interface DiscoveryRepository {
    suspend fun search(query: DiscoveryQuery): DiscoveryResults

    /** Sources enabled for discovery right now (settings-resolved). */
    suspend fun enabledSources(): List<BookSource>
}
