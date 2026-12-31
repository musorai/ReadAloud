// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.portability

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.db.entity.PlaybackPositionEntity
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource

class Phase0PortabilityV1Test {
    @Test
    fun positionMergeHonorsUpdatedAt() {
        val base = PortableSnapshot().update(mapOf(POSITION_KEY to position(updatedAt = 100)))
        val local = base.update(mapOf(POSITION_KEY to position(updatedAt = 200)))
        val remote = base.update(mapOf(POSITION_KEY to position(updatedAt = 300)))

        val remoteWins = mergePortable(base, local, remote)
        assertTrue(remoteWins.conflicts.isEmpty())
        assertEquals(remote.records.getValue(POSITION_KEY), remoteWins.merged.records.getValue(POSITION_KEY))

        val newerLocal = base.update(mapOf(POSITION_KEY to position(updatedAt = 400)))
        val localWins = mergePortable(base, newerLocal, remote)
        assertTrue(localWins.conflicts.isEmpty())
        assertEquals(newerLocal.records.getValue(POSITION_KEY), localWins.merged.records.getValue(POSITION_KEY))
    }

    @Test
    fun uncachedLocalPositionsAreCollectedAndExternalAuthorityExcluded() {
        val uncached = positionEntity(BookSource.LIBRIVOX, updatedAt = 200)
        val collected = collectPortablePosition(uncached, cachedBook = null)

        assertNotNull(collected)
        val (key, payload) = checkNotNull(collected)
        assertEquals(POSITION_KEY, key)
        assertEquals(uncached, Json.decodeFromJsonElement<PlaybackPositionEntity>(payload.jsonObject.getValue("position")))
        assertEquals("", payload.jsonObject.getValue("book").jsonObject.getValue("title").jsonPrimitive.content)

        val external = positionEntity(BookSource.ABS_SERVER, updatedAt = 300)
        val externalBook = Book("book-1", BookSource.ABS_SERVER, "Private", "Author")
        assertNull(collectPortablePosition(external, externalBook))
        assertNull(collectPortablePosition(uncached.copy(bookSource = "UNKNOWN_SOURCE"), cachedBook = null))
    }

    @Test
    fun bookmarkPayloadAndEncryptionEnvelopeRemainV1() {
        val saved = Book("saved-1", BookSource.KNIGAVUHE, "Saved book", "Author")
        val key = "bookmark|${Json.encodeToString(listOf(saved.source.name, saved.id))}"
        val snapshot = PortableSnapshot().update(mapOf(key to Json.encodeToJsonElement(saved)))

        val encrypted = DiscoveryBackup.encrypt(snapshot, "long portable secret".toCharArray())
        assertArrayEquals(byteArrayOf(0x52, 0x41, 0x4c, 0x44, 0x01), encrypted.copyOf(5))

        val decrypted = DiscoveryBackup.decrypt(encrypted, "long portable secret".toCharArray())
        assertEquals(1, decrypted.schema)
        assertEquals(setOf(key), decrypted.records.keys)
        assertEquals(saved, Json.decodeFromJsonElement<Book>(checkNotNull(decrypted.records.getValue(key).value)))
    }

    private fun position(source: BookSource = BookSource.LIBRIVOX, updatedAt: Long): JsonElement = buildJsonObject {
        put("book", Json.encodeToJsonElement(Book(
            id = "book-1",
            source = source,
            title = "Portable book",
            author = "Author",
            offlineMetadata = true,
        )))
        put("position", Json.encodeToJsonElement(positionEntity(source, updatedAt)))
    }

    private fun positionEntity(source: BookSource, updatedAt: Long) = PlaybackPositionEntity(
        bookId = "book-1",
        bookSource = source.name,
        chapterId = "chapter-1",
        positionMs = updatedAt,
        updatedAt = updatedAt,
    )

    private companion object {
        const val POSITION_KEY = "position|[\"LIBRIVOX\",\"book-1\"]"
    }
}
