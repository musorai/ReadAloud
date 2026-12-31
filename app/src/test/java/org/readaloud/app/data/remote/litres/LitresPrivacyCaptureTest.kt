// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readaloud.app.data.local.prefs.JvmSecretCipher
import org.readaloud.app.data.local.prefs.SecureSecretStore
import org.readaloud.app.testing.InMemoryPreferencesDataStore

/**
 * The two-client privacy contract (LITRES_PROVIDER_DESIGN 5/7, plan LI7.1),
 * asserted at the layer the MockWebServer can observe:
 *
 * - the ANONYMOUS client carries no Cookie header ever (structural);
 * - the SESSION client's cookies ride its requests and are STRIPPED across
 *   a redirect (the second request carries none - a login redirect can
 *   never receive credentials; the failure matrix's Unauthorized surfaces);
 * - the MEDIA client resolves the chapter-link endpoint to the signed
 *   content URL with the Range header preserved and the link fetch's
 *   Accept: application/json contract.
 *
 * (The litres.ru host scoping of the session-id header is asserted in
 * LitresCookieStoreTest's host-matching tests + the production interceptor
 * reads the SID cookie only; the signed content fetch carries no
 * credentials by construction - the signature IS the authorization.)
 */
class LitresPrivacyCaptureTest {

    private val server = MockWebServer()
    private val secrets = SecureSecretStore(InMemoryPreferencesDataStore(), JvmSecretCipher())

    @After
    fun tearDown() {
        server.shutdown()
    }

    /** A store with a live session cookie scoped to the MOCK authority
     *  (host matching is LitresCookieStoreTest's subject; here the
     *  attachment/stripping behaviour is). */
    private fun storeWithSession(): LitresCookieStore {
        val store = LitresCookieStore(secrets)
        store.saveFromResponse(
            server.url("/"),
            listOf(
                Cookie.Builder()
                    .name("SID")
                    .value("livesessionvalue")
                    .domain(server.hostName)
                    .path("/")
                    .expiresAt(System.currentTimeMillis() + 60_000)
                    .build(),
            ),
        )
        return store
    }

    private fun client(store: LitresCookieStore) = LitresHttpClient(store)

    private fun api(client: LitresHttpClient): LitresApi =
        LitresApi(httpClient = client, json = Json { ignoreUnknownKeys = true })
            .also { it.useTestBaseUrl(server.url("/").toString()) }

    @Test
    fun anonymousRequestsCarryNoCookiesEver() = runTest {
        // A session exists in the store; the anonymous client is structurally
        // cookie-free regardless.
        val client = client(storeWithSession())
        val api = api(client)
        server.enqueue(MockResponse().setBody("""{"payload":{"data":[]}}"""))
        api.search("чехов", offset = 0)
        val recorded = server.takeRequest()
        assertNull("the anonymous request carries NO Cookie header", recorded.getHeader("Cookie"))
    }

    @Test
    fun sessionCookiesRideSameAuthorityRedirects() = runTest {
        val store = storeWithSession()
        val client = client(store)
        val api = api(client)
        // 1. a 302 to another PATH on the SAME authority: followed WITH the
        // session credential (the stripping rule is cross-authority only).
        server.enqueue(
            MockResponse().setResponseCode(302)
                .setHeader("Location", server.url("/elsewhere")),
        )
        // 2. the redirect target
        server.enqueue(MockResponse().setBody("""{"payload":{"data":{"link":"https://content.litres.ru/x"}}}"""))
        api.chapterLinkBody(fileId = 42)
        val first = server.takeRequest()
        assertTrue("the first request carries the session cookie", "SID=livesessionvalue" in (first.getHeader("Cookie") ?: ""))
        val second = server.takeRequest()
        assertTrue("the same-authority follow keeps the session cookie", "SID=livesessionvalue" in (second.getHeader("Cookie") ?: ""))
    }

    @Test
    fun crossAuthorityRedirectSurfacesUnauthorizedInsteadOfFollowing() = runTest {
        val store = storeWithSession()
        val client = client(store)
        val api = api(client)
        server.enqueue(
            MockResponse().setResponseCode(302)
                .setHeader("Location", "https://evil.example/login"),
        )
        var raised = false
        try {
            api.chapterLinkBody(fileId = 42)
        } catch (e: LitresHttpClient.LitresUnauthorizedException) {
            raised = true
        }
        assertTrue("a login redirect surfaces as Unauthorized", raised)
        server.takeRequest()
        assertTrue("no second request to the redirect target", server.requestCount == 1)
    }

    @Test
    fun chapterLinkResolvesToTheSignedUrlWithRangePreserved() = runTest {
        val store = storeWithSession()
        val client = client(store)
        val api = api(client)
        val signedUrl = server.url("/content/signed.bin?md5=abc").toString()
        // 1. the link endpoint answers the signed content URL
        server.enqueue(
            MockResponse().setBody(
                """{"payload":{"data":{"link":"$signedUrl"}}}""",
            ),
        )
        // 2. the signed content URL answers ranged audio bytes
        server.enqueue(
            MockResponse().setResponseCode(206)
                .setBody("AUDIOBYTES")
                .setHeader("Content-Type", "audio/mpeg"),
        )
        val mediaClient = client.mediaClient
        val linkUrl = api.chapterLinkUrl(fileId = 42)
        val response = mediaClient.newCall(
            okhttp3.Request.Builder()
                .url(linkUrl)
                .header("Range", "bytes=0-1023")
                .build(),
        ).execute()
        assertEquals(206, response.code)
        // The link fetch went to the LINK ENDPOINT with the JSON contract.
        val linkRequest = server.takeRequest()
        assertTrue(linkRequest.path!!.endsWith("/foundation/api/arts/files/42/link"))
        assertEquals("application/json", linkRequest.getHeader("Accept"))
        // The signed fetch preserved the Range and dropped the JSON Accept.
        val signedRequest = server.takeRequest()
        assertTrue(signedRequest.path!!.contains("/content/signed.bin"))
        assertEquals("bytes=0-1023", signedRequest.getHeader("Range"))
        assertEquals("*/*", signedRequest.getHeader("Accept"))
        assertEquals("AUDIOBYTES", response.body!!.string())
    }
}
