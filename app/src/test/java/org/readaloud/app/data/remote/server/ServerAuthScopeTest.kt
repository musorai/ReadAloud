// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.server

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.remote.abs.AbsAuthInterceptor
import org.readaloud.app.data.remote.abs.AbsHostHolder
import org.readaloud.app.data.remote.abs.AbsTokenHolder

class ServerAuthScopeTest {
    private val registry = ServerAuthRegistry()

    @Test
    fun canonicalOriginAndSegmentPrefixMustMatch() {
        val base = "HTTP://MyServer.Example.:8080/abs-server".toHttpUrl()

        assertTrue(registry.matches(base, "http://myserver.example:8080/abs-server".toHttpUrl()))
        assertTrue(registry.matches(base, "http://MYSERVER.example:8080/abs-server/api/items".toHttpUrl()))
        assertTrue(
            registry.matches(
                "https://example.test/abs".toHttpUrl(),
                "https://example.test:443/abs/media".toHttpUrl(),
            ),
        )

        assertFalse(registry.matches(base, "http://myserver.example.evil:8080/abs-server/api".toHttpUrl()))
        assertFalse(registry.matches(base, "http://myserver.example:8081/abs-server/api".toHttpUrl()))
        assertFalse(registry.matches(base, "https://myserver.example:8080/abs-server/api".toHttpUrl()))
        assertFalse(registry.matches(base, "http://myserver.example:8080/abs-server-evil/api".toHttpUrl()))
        assertFalse(registry.matches(base, "http://user@myserver.example:8080/abs-server/api".toHttpUrl()))
        assertFalse(
            registry.matches(
                "http://user:pass@myserver.example:8080/abs-server/".toHttpUrl(),
                "http://myserver.example:8080/abs-server/api".toHttpUrl(),
            ),
        )

        fun execute(url: String, configuredBase: String? = null) {
            val baseUrl = configuredBase?.toHttpUrl()
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    CleartextPolicyInterceptor { candidate -> registry.matches(baseUrl, candidate) },
                )
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("ok")
                        .body("".toResponseBody())
                        .build()
                }
                .build()
            client.newCall(Request.Builder().url(url).build()).execute().close()
        }

        execute("http://192.168.1.10:8080/abs-server/media", "http://192.168.1.10:8080/abs-server/")
        execute("http://127.0.0.1:8080/local-fixture")
        execute("https://example.test/public")
        assertThrows(IOException::class.java) {
            execute("http://192.168.1.10:8080/public", base.toString())
        }
        assertThrows(IOException::class.java) {
            execute("http://example.test/public", "http://example.test/")
        }
    }

    @Test
    fun redirectNeverReinjectsCredentialsOrCookies() {
        val source = MockWebServer()
        val destination = MockWebServer()
        source.start()
        destination.start()
        try {
            val tokens = AbsTokenHolder().apply { set("secret-token") }
            val hosts = AbsHostHolder().apply { set(source.url("/").toString()) }
            val client = OkHttpClient.Builder()
                .addInterceptor(AbsAuthInterceptor(tokens, hosts))
                .build()

            for (code in listOf(302, 307)) {
                source.enqueue(
                    MockResponse()
                        .setResponseCode(code)
                        .setHeader("Location", destination.url("/landed")),
                )
                destination.enqueue(MockResponse().setBody("ok"))

                client.newCall(
                    Request.Builder()
                        .url(source.url("/private/start"))
                        .header("Cookie", "source-session=secret")
                        .build(),
                ).execute().use { assertEquals(200, it.code) }

                val sourceRequest = source.takeRequest(5, TimeUnit.SECONDS)!!
                val destinationRequest = destination.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("Bearer secret-token", sourceRequest.getHeader("Authorization"))
                assertNull(destinationRequest.getHeader("Authorization"))
                assertNull(destinationRequest.getHeader("Cookie"))
            }
        } finally {
            source.shutdown()
            destination.shutdown()
        }
    }
}
