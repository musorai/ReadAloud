// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore
import retrofit2.Retrofit

class AbsUploadTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var client: AbsClient
    private lateinit var hostHolder: AbsHostHolder

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val dataStore = InMemoryPreferencesDataStore()
        val tokenHolder = AbsTokenHolder()
        hostHolder = AbsHostHolder()
        tokenHolder.set("tok")
        hostHolder.set(server.url("/").toString())
        val json = Json { ignoreUnknownKeys = true }
        val ok = OkHttpClient.Builder()
            .addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder))
            .build()
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(ok)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AbsApi::class.java)
        client = AbsClient(
            api, json, dataStore, tokenHolder, hostHolder, SecureSecretStore(dataStore, JvmSecretCipher()),
        )
    }

    @After
    fun tearDown() = server.shutdown()

    private fun stagedFile(name: String, bytes: Int = 16): File {
        val f = File(tmp.root, name)
        f.writeBytes(ByteArray(bytes) { (it % 251).toByte() })
        return f
    }

    @Test
    fun uploadSendsMultipartWithIdentityAndFiles() = runTest {
        server.enqueue(MockResponse().setResponseCode(200))
        val response = client.upload(
            title = "Test Book",
            author = "Author A",
            libraryId = "lib1",
            folderId = "fol1",
            files = listOf("ch1.mp3" to stagedFile("ch1.mp3"), "ch2.mp3" to stagedFile("ch2.mp3", 32)),
        )
        response.body()?.close()
        val recorded = server.takeRequest()
        assertEquals("/api/upload", recorded.path)
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("name=\"title\""))
        assertTrue(body.contains("Test Book"))
        assertTrue(body.contains("name=\"author\""))
        assertTrue(body.contains("name=\"library\""))
        assertTrue(body.contains("lib1"))
        assertTrue(body.contains("name=\"folder\""))
        assertTrue(body.contains("ch1.mp3"))
        assertTrue(body.contains("ch2.mp3"))
    }

    @Test
    fun permissionDeniedSurfaces403() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        val response = client.upload("T", "A", "lib1", "fol1", listOf("f.mp3" to stagedFile("f.mp3")))
        assertEquals(403, response.code())
        response.body()?.close()
    }

    @Test
    fun existingDirectorySurfaces500() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        val response = client.upload("T", "A", "lib1", "fol1", listOf("f.mp3" to stagedFile("f.mp3")))
        assertEquals(500, response.code())
        response.body()?.close()
    }
}