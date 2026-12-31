// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.abs

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * The test register's missing `PublicAdapterNoAbsAuthTest` (F3.12): the Bearer
 * token must be attached ONLY to requests under the configured Audiobookshelf
 * base (scheme, host, port, path prefix — F3.2/H9). Public adapters
 * (LibriVox / archive.org / akniga) and look-alike routes never receive it.
 *
 * The interceptor is exercised through a real OkHttp chain that short-circuits
 * before connecting, so https and foreign-host routes need no socket.
 */
class PublicAdapterNoAbsAuthTest {

    private lateinit var tokenHolder: AbsTokenHolder
    private lateinit var hostHolder: AbsHostHolder

    /** The configured ABS server base for the tests in this class. */
    private val base = "http://myserver.example:8080/abs-server/"

    @Before
    fun setUp() {
        tokenHolder = AbsTokenHolder()
        hostHolder = AbsHostHolder()
        hostHolder.set(base)
        tokenHolder.set("secret-token")
    }

    /** Runs the interceptor chain and returns the Authorization header it produced. */
    private fun authHeaderFor(url: HttpUrl): String? {
        var seen: Request? = null
        val client = OkHttpClient.Builder()
            .addInterceptor(AbsAuthInterceptor(tokenHolder, hostHolder))
            .addInterceptor { chain ->
                seen = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("ok")
                    .body("{}".toResponseBody(null))
                    .build()
            }
            .build()
        client.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string() }
        return seen?.header("Authorization")
    }

    @Test
    fun foreignHostCarriesNoToken() {
        // LibriVox/archive.org/akniga: a different host on a foreign port.
        assertNull(authHeaderFor("https://librivox.org/api/feed/".toHttpUrl()))
    }

    @Test
    fun otherPortCarriesNoToken() {
        assertNull(authHeaderFor("http://myserver.example:9090/abs-server/api/x".toHttpUrl()))
    }

    @Test
    fun otherSchemeCarriesNoToken() {
        assertNull(authHeaderFor("https://myserver.example:8080/abs-server/api/x".toHttpUrl()))
    }

    @Test
    fun outsideThePathPrefixCarriesNoToken() {
        // Same host and port, but a path OUTSIDE the configured prefix: a
        // public route on a shared host must stay anonymous.
        assertNull(authHeaderFor("http://myserver.example:8080/public/api/x".toHttpUrl()))
    }

    @Test
    fun mixedCaseHostMatchesTheLowercasedBase() {
        // The normalized base lower-cases the host (H9), so a mixed-case
        // request to the same server still matches and carries the token.
        assertEquals(
            "Bearer secret-token",
            authHeaderFor("http://MyServer.Example:8080/abs-server/api/libraries/lib1/items".toHttpUrl()),
        )
    }

    @Test
    fun configuredPathPrefixCarriesTheToken() {
        assertEquals(
            "Bearer secret-token",
            authHeaderFor("http://myserver.example:8080/abs-server/api/libraries/lib1/items".toHttpUrl()),
        )
    }

    @Test
    fun mixedCaseSchemeInStoredBaseStillMatches() {
        // A user-entered "HTTP://..." base normalizes to the same matcher.
        hostHolder.set("HTTP://MyServer.Example:8080/abs-server")
        assertEquals(
            "Bearer secret-token",
            authHeaderFor("http://myserver.example:8080/abs-server/api/x".toHttpUrl()),
        )
    }
}
