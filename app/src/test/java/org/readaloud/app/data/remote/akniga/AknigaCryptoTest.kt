// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.akniga

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Decryption tests against RECORDED LIVE FIXTURES (app/src/test/fixtures/akniga/).
 * The res blobs were captured 2026-12-05 and verified against the site player's
 * own plh.getHres() output in Node. If akniga rotates its passphrases, these
 * fixtures still pass (they are historical), but live decryption will fail and
 * the app falls back to the browser path.
 */
class AknigaCryptoTest {

    private val crypto = AknigaCrypto()
    private val json = Json { ignoreUnknownKeys = true }

    private fun resFromFixture(name: String): String {
        val text = File("src/test/fixtures/akniga/$name").readText()
        val root = json.parseToJsonElement(text)
        val resElement = (root as kotlinx.serialization.json.JsonObject)["res"]
        return (resElement as kotlinx.serialization.json.JsonPrimitive).content
    }

    @Test
    fun `decrypts single-chapter book res from fixture`() {
        val res = resFromFixture("bookdata_nohls.json")
        val url = crypto.decryptRes(res)
        assertNotNull("decryption failed - passphrase may have rotated", url)
        assertTrue(url!!.startsWith("https://r1.akniga.club/s/b/103663/"))
        assertTrue(url.contains(".mp3?res="))
        assertTrue(url.contains("expires="))
    }

    @Test
    fun `decrypts multi-chapter book res from fixture`() {
        val res = resFromFixture("bookdata_2653.json")
        val url = crypto.decryptRes(res)
        assertNotNull(url)
        assertTrue(url!!.startsWith("https://r1.akniga.club/s/b/2653/"))
    }

    @Test
    fun `returns null for garbage input`() {
        assertNull(crypto.decryptRes("not json at all"))
        assertNull(crypto.decryptRes("""{"ct":"!!!!","s":"zz"}"""))
    }
}