// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * The API-level envelope decode (the release regression the emulator smoke
 * caught: `payload.data` is the ART/GROUP/REVIEW ARRAY while `pagination`
 * is its envelope SIBLING - decoding the array into the wrapper OBJECT
 * broke search, the free lane and files/grouped in the R8 build, invisible
 * to element-level DTO tests). Every call here serves the verbatim LI0
 * fixture envelopes through a real HTTP round trip.
 */
class LitresApiDecodeTest {

    private val server = MockWebServer()

    private fun fixture(name: String) = File("src/test/fixtures/litres/$name").readText()

    private fun api(): LitresApi {
        val client = LitresHttpClient(
            LitresCookieStore(
                SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher()),
            ),
        )
        return LitresApi(httpClient = client, json = Json { ignoreUnknownKeys = true })
            .also { it.useTestBaseUrl(server.url("/").toString().removeSuffix("/")) }
    }

    @Test
    fun searchDecodesTheArtArrayAndThePaginationSibling() = runTest {
        server.enqueue(MockResponse().setBody(fixture("search_offset0.json")))
        val (page, pagination) = api().search("фитцек", offset = 0)
        // THE regression: data is the art array (10 items, mixed types) and
        // pagination lives beside it - the wrapper-object decode returned
        // zero arts here.
        assertEquals(10, page.data.size)
        assertTrue(page.data.any { it.artType == 1 })
        assertTrue(page.data.any { it.artType == 0 })
        assertEquals("/api/arts?searches=%D1%84%D0%B8%D1%82%D1%86%D0%B5%D0%BA&types=1&offset=10",
            pagination?.nextPage)
    }

    @Test
    fun freeCollectionDecodesTheFullFreePage() = runTest {
        server.enqueue(MockResponse().setBody(fixture("collection_free_audiobooks_offset0.json")))
        val (page, pagination) = api().freeCollectionArts(offset = 0)
        assertEquals(24, page.data.size)
        // LI0.4: every collection item is a free audio book with a trial.
        assertTrue(page.data.all { it.isFree == true && it.artType == 1 })
        assertTrue(page.data.all { it.previewFileId != null })
        assertEquals("73447793", page.data.first().id.toString())
        assertTrue(pagination?.nextPage!!.contains("offset=24"))
    }

    @Test
    fun filesGroupedDecodesTheGroupArray() = runTest {
        server.enqueue(MockResponse().setBody(fixture("files_grouped_multi.json")))
        val groups = api().filesGrouped(54990486)
        val chapters = groups.first { it.fileType == "standard_quality_mp3" }
        assertEquals(60, chapters.files.size)
        assertEquals("01.mp3", chapters.files.first().filename)
        assertEquals(1061L, chapters.files.first().seconds)
    }

    @Test
    fun artDecodesTheSingleObjectPayload() = runTest {
        server.enqueue(MockResponse().setBody(fixture("meta_trial_book.json")))
        val art = api().art(54990486)
        assertEquals("Пациент особой клиники", art.title)
        assertTrue(art.previewFileId != null)
    }
}
