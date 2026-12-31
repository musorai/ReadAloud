// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.local

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.readaloud.app.domain.model.Book

/**
 * The cached search-page envelope (F5 review fix 3): the cached JSON carries
 * the page's continuation flags ([fullPage], [nextCursor]) alongside the
 * books, so a CACHE HIT keeps load-more working instead of ending it.
 *
 * Rows written before this change store a bare book list; [decode] falls back
 * to that shape (flags default to "no continuation", which is what those rows
 * meant).
 */
@Serializable
data class CachedPageEnvelope(
    val books: List<Book> = emptyList(),
    val fullPage: Boolean = false,
    val nextCursor: String? = null,
) {
    companion object {
        private val listSerializer = ListSerializer(Book.serializer())

        fun encode(json: Json, books: List<Book>, fullPage: Boolean, nextCursor: String?): String =
            json.encodeToString(
                CachedPageEnvelope.serializer(),
                CachedPageEnvelope(books, fullPage, nextCursor),
            )

        fun decode(json: Json, resultsJson: String): CachedPageEnvelope {
            val cacheJson = Json(from = json) {
                ignoreUnknownKeys = true
                coerceInputValues = true
            }
            return runCatching {
                cacheJson.decodeFromString(CachedPageEnvelope.serializer(), resultsJson)
            }.recoverCatching {
                // Legacy row: a bare list. No flags were stored, so none are served.
                CachedPageEnvelope(books = cacheJson.decodeFromString(listSerializer, resultsJson))
            }.getOrThrow()
        }

        /** A malformed current or legacy row is a cache miss, never a repository crash. */
        fun decodeOrNull(json: Json, resultsJson: String): CachedPageEnvelope? =
            runCatching { decode(json, resultsJson) }.getOrNull()
    }
}
