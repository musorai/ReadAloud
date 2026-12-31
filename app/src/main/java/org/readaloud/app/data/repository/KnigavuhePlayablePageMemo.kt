// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import org.readaloud.app.data.remote.knigavuhe.KnigavuheBookPage

/**
 * Verified-playable page memo for Knigavuhe validation (F5 review fix 5):
 * a book page that was fetched, parsed and verified playable is kept here,
 * so repeated validations of the SAME books - Home's continue-series lane
 * re-validates every followed series on every refresh - cost ZERO requests
 * instead of one GET per card. Entries expire after [TTL_MS] (audio URLs
 * rotate on a ~61h window, so a stale page must re-fetch well before that)
 * and the map is capped (a series shelf never grows it unboundedly).
 */
@Singleton
class KnigavuhePlayablePageMemo @Inject constructor() {

    private data class Entry(val page: KnigavuheBookPage, val at: Long)

    private val pages = ConcurrentHashMap<String, Entry>()

    fun get(bookId: String): KnigavuheBookPage? =
        pages[bookId]?.takeIf {
            System.currentTimeMillis() - it.at < TTL_MS
        }?.page

    fun put(bookId: String, page: KnigavuheBookPage) {
        if (pages.size >= MAX_ENTRIES) {
            // Bound the memory: drop the oldest quarter (approximate is fine
            // for a cache - a miss just re-fetches).
            val cutoff = System.currentTimeMillis() - TTL_MS / 2
            pages.entries.removeIf { it.value.at < cutoff }
            if (pages.size >= MAX_ENTRIES) pages.clear()
        }
        pages[bookId] = Entry(page, System.currentTimeMillis())
    }

    private companion object {
        /** Re-validate well inside the CDN's ~61h URL rotation window. */
        const val TTL_MS = 6L * 60L * 60L * 1000L
        const val MAX_ENTRIES = 200
    }
}
