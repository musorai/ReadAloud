// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.portability

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryBackupTest {
    @Test
    fun encryptedFileRejectsTamperingAndTheWrongPassphrase() {
        val password = "long portable secret".toCharArray()
        val snapshot = PortableSnapshot().update(mapOf("profile|marker" to JsonPrimitive("Private Marker")))
        val encrypted = DiscoveryBackup.encrypt(snapshot, password)
        assertFalse(encrypted.decodeToString().contains("Private Marker"))
        assertFalse(encrypted.contentEquals(DiscoveryBackup.encrypt(snapshot, password)))
        assertEquals(snapshot, DiscoveryBackup.decrypt(encrypted, password))
        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            DiscoveryBackup.decrypt(encrypted, "different password".toCharArray())
        }
        encrypted[encrypted.lastIndex] = (encrypted.last() + 1).toByte()
        assertThrows(javax.crypto.AEADBadTagException::class.java) { DiscoveryBackup.decrypt(encrypted, password) }
    }

    @Test
    fun independentEditsAndTombstonesMergeWhileConflictingEditsWaitForTheUser() {
        val first = JsonPrimitive("old")
        val base = PortableSnapshot().update(mapOf("profile|one" to first, "profile|two" to first, "rating|three" to first))
        val local = base.update(base.values() - "profile|two" + ("profile|one" to JsonPrimitive("device A")))
        val remote = base.update(base.values() + mapOf(
            "profile|one" to JsonPrimitive("device B"), "rating|three" to JsonPrimitive("new stars"),
        ))
        val review = mergePortable(base, local, remote)
        assertEquals("profile|one", review.conflicts.single().key)
        assertNull(review.merged.records.getValue("profile|two").value)
        assertEquals(JsonPrimitive("new stars"), review.merged.records.getValue("rating|three").value)
        assertThrows(IllegalArgumentException::class.java) { review.resolved(emptyMap()) }
        val resolved = review.resolved(mapOf("profile|one" to true))
        assertEquals(JsonPrimitive("device B"), resolved.records.getValue("profile|one").value)
        assertEquals(3L, resolved.records.getValue("profile|one").version)
    }

    @Test
    fun aWeakValidatorIsReadAgainRatherThanUsedForAWrite() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = PrivateWebDav(OkHttpClient())
            val url = client.target(server.url("/personal.backup").toString())
            server.enqueue(MockResponse().setResponseCode(200).addHeader("ETag", "W/\"fresh\""))
            server.enqueue(MockResponse().setResponseCode(200).addHeader("ETag", "\"fresh\"").setBody("encrypted"))
            assertEquals("\"fresh\"", client.read(url, "", "").etag)
            repeat(2) { assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS)?.method) }
        }
    }

    @Test
    fun webDavWritesAreConditionalAndRedirectsAreNotFollowed() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = PrivateWebDav(OkHttpClient())
            val url = client.target(server.url("/family.backup").toString())
            val blob = byteArrayOf(12, 43, 19)
            server.enqueue(MockResponse().setResponseCode(404))
            assertNull(client.read(url, "", "").etag)
            server.enqueue(MockResponse().setResponseCode(201))
            client.write(url, "", "", blob, null)
            assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS)?.method)
            val create = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("*", create.getHeader("If-None-Match"))
            assertArrayEquals(blob, create.body.readByteArray())

            server.enqueue(MockResponse().setResponseCode(200).addHeader("ETag", "\"one\"").setBody("encrypted"))
            val previous = client.read(url, "", "")
            server.enqueue(MockResponse().setResponseCode(412))
            assertTrue(runCatching { client.write(url, "", "", blob, previous.etag) }.exceptionOrNull() is WebDavConflictException)
            server.takeRequest(2, TimeUnit.SECONDS)
            assertEquals("\"one\"", server.takeRequest(2, TimeUnit.SECONDS)?.getHeader("If-Match"))

            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/other"))
            assertTrue(runCatching { client.read(url, "", "") }.isFailure)
            assertEquals("/family.backup", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
        }
    }
}
