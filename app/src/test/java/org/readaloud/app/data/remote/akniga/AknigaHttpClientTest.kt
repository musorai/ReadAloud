package org.readaloud.app.data.remote.akniga

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Regression test for the v0.0.1/v0.0.2 self-deadlock: getBookData acquired the
 * client mutex and then called getToken/ensureSecurityKey, which acquire the same
 * non-reentrant kotlinx Mutex - the call suspended forever and the book detail
 * screen spun indefinitely.
 *
 * Runs the full getBookData flow against MockWebServer using recorded fixture
 * responses. The withTimeout makes the deadlock failure mode an explicit test
 * failure instead of a hang. Also verifies item parsing and res decryption
 * against the recorded live data.
 */
class AknigaHttpClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: AknigaHttpClient

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        client = AknigaHttpClient(AknigaCrypto(), Json { ignoreUnknownKeys = true }, base)
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun `getBookData completes without deadlocking and decrypts the audio url`() = runBlocking {
        // 1. book page containing the security key (fetched by ensureSecurityKeyLocked)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("<html><script>var LIVESTREET_SECURITY_KEY = 'fef6c10df2ec1c3527051208f2be5f1a';</script></html>")
                .setHeader("Content-Type", "text/html")
        )
        // 2. token response
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"token":"dGVzdHRva2Vu","sMsgTitle":"","sMsg":"","bStateError":false}""")
                .setHeader("Content-Type", "application/json")
        )
        // 3. book data with the recorded res blob (decrypts with candidate passphrase #1)
        val bookDataJson = File("src/test/fixtures/akniga/bookdata_nohls.json").readText()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(bookDataJson)
                .setHeader("Content-Type", "application/json")
        )

        val base = server.url("/").toString().trimEnd('/')
        val referer = "$base/vecherov-sergey-ezhik-pushok"

        // Before the mutex fix this hung forever; the timeout turns that into a failure
        val data = withTimeout(30_000) {
            client.getBookData("103663", referer)
        }

        // Items parsed from the recorded fixture
        assertEquals("Вечеров Сергей – Ежик Пушок", data.title)
        assertEquals(1, data.items.size)
        assertEquals("Ежик Пушок", data.items[0].title)
        assertEquals(355L, data.items[0].duration)
        assertEquals(0L, data.items[0].timeFromStart)

        // res blob decrypted to the recorded CDN URL
        assertNotNull("audioUrl should decrypt from the fixture res blob", data.audioUrl)
        assertTrue(
            "unexpected audioUrl: ${data.audioUrl}",
            data.audioUrl!!.startsWith("https://r1.akniga.club/s/b/103663/"),
        )

        // All three requests hit the expected endpoints in order
        val paths = (0 until 3).map { server.takeRequest(5, TimeUnit.SECONDS)?.path.orEmpty() }
        assertTrue(paths[0].endsWith("vecherov-sergey-ezhik-pushok"))
        assertEquals("/ajax/player/token", paths[1])
        assertEquals("/ajax/b/103663", paths[2])
    }
}