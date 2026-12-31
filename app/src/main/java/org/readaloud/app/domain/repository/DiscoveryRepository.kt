// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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

    /** Looks for recording availability without spending the interactive search budget. */
    suspend fun findAvailability(query: DiscoveryQuery): DiscoveryResults =
        search(query.copy(includeEntities = false))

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
