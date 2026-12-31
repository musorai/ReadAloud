// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sources register row (docs/e2e-testing.md Phase 14): the [BookSource]
 * enum is @Serializable and round-trips through kotlinx.serialization for
 * every entry (the toolchain compile check - notably the ABS_SERVER member,
 * whose literal name the Kotlin toolchain mis-resolves on this enum), and
 * [BookSource.fromStored] falls back to LIBRIVOX for unknown stored values
 * instead of crashing an older install reading a newer one's rows.
 */
class BookSourceSerializationTest {

    private val json = Json

    @Test
    fun everyEntryRoundTripsThroughJson() {
        for (source in BookSource.entries) {
            val encoded = json.encodeToString(BookSource.serializer(), source)
            assertEquals("unexpected encoding for $source", "\"${source.name}\"", encoded)
            assertEquals(
                "round trip failed for $source",
                source,
                json.decodeFromString(BookSource.serializer(), encoded),
            )
        }
    }

    @Test
    fun bookJsonCarriesTheSourceThroughARoundTrip() {
        val book = Book(
            id = "b1",
            source = BookSource.ABS_SERVER,
            title = "Server Copy",
            author = "A",
        )
        val encoded = json.encodeToString(Book.serializer(), book)
        assertEquals(book, json.decodeFromString(Book.serializer(), encoded))
        assertTrue(encoded.contains("\"ABS_SERVER\""))
    }

    @Test
    fun fromStoredResolvesEveryEntryAndFallsBackForUnknownValues() {
        // Exact stored names resolve to their entry.
        for (source in BookSource.entries) {
            assertEquals(source, BookSource.fromStored(source.name))
        }
        // A value written by a newer version must never crash an older one's
        // Room Flow paths: unknown values fall back to LIBRIVOX.
        assertEquals(BookSource.LIBRIVOX, BookSource.fromStored("WIKIMEDIA"))
        assertEquals(BookSource.LIBRIVOX, BookSource.fromStored("audiobookshelf"))
        assertEquals(BookSource.LIBRIVOX, BookSource.fromStored(""))
    }

    @Test
    fun strictJsonDecodingRejectsUnknownEnumValues() {
        // The fallback above is the lenient read path; the strict serializer
        // itself refuses an unknown name (that is why fromStored exists).
        assertThrows(Exception::class.java) {
            json.decodeFromString(BookSource.serializer(), "\"WIKIMEDIA\"")
        }
    }
}
