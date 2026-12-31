// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import org.readaloud.app.data.remote.knigavuhe.KnigavuheSearchResult

/**
 * Single-slot memo of the most recent parsed Knigavuhe search page (review
 * remediation M13): the federated text path fetches page 0 for the books and
 * the entity fan-out derives its refs from the SAME page, so the second
 * reader reuses the parsed cards instead of re-fetching. The entry is
 * replaced on every new search and expires quickly; a miss just re-fetches
 * (never serves stale results).
 */
@Singleton
class KnigavuheSearchPageMemo @Inject constructor() {

    private data class Entry(
        val query: String,
        val cards: List<KnigavuheSearchResult>,
        val at: Long,
    )

    @Volatile
    private var entry: Entry? = null

    fun put(query: String, cards: List<KnigavuheSearchResult>) {
        entry = Entry(normalize(query), cards, System.currentTimeMillis())
    }

    fun get(query: String): List<KnigavuheSearchResult>? =
        entry?.takeIf {
            it.query == normalize(query) &&
                System.currentTimeMillis() - it.at < TTL_MS
        }?.cards

    private fun normalize(query: String): String = query.trim().lowercase()

    private companion object {
        /** Long enough to bridge the books->entities fan-out, short enough to never lie. */
        const val TTL_MS = 15_000L
    }
}
